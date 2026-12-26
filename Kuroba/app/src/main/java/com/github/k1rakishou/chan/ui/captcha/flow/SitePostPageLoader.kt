package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.common.CookieBuilder
import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Opens [page] in a [WebView], fills the post form and finds out when the post was sent. The page can't call anything in
 * the app and only gets the files that the user has attached to this post.
 * */
internal class SitePostPageLoader(
  private val webView: WebView,
  private val page: SitePostPage,
  private val confirmFiles: (names: List<String>, onResult: (Boolean) -> Unit) -> Unit,
  private val onMessage: (String) -> Unit,
  private val onNavigationBlocked: (String) -> Unit
) {
  private val result = CompletableDeferred<SitePostPage.Result>()
  private var unusedFiles = listOf<Uri>()
  private var pageScope: CoroutineScope? = null
  private var attachJob: Job? = null

  // Are changed on a background thread
  @Volatile
  private var formSubmitted = false
  @Volatile
  private var lastBackgroundPostTime = 0L

  fun finish() {
    val currentThreadNo = webView.url?.toHttpUrlOrNull()
      ?.takeIf { url -> isSitePage(url) }
      ?.let { url -> page.parsePostedUrl(url) }
      ?.threadNo
    result.complete(SitePostPage.Result(currentThreadNo ?: page.threadNo, 0L))
  }

  fun toggleWholePage() {
    if (isSitePage(webView.url)) {
      webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, SitePostPage.TOGGLE_WHOLE_PAGE_SCRIPT), null)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  suspend fun awaitPosted(): SitePostPage.Result {
    val shareDir = File(AndroidUtils.appContext.cacheDir, "share_files")
    val filesDir = File(shareDir, "$FILES_DIR_PREFIX${System.currentTimeMillis()}")
    openedPagesCount.incrementAndGet()

    try {
      withContext(Dispatchers.IO) {
        // The app could have been killed the last time
        shareDir.listFiles { file -> file.name.startsWith(FILES_DIR_PREFIX) }?.forEach { it.deleteRecursively() }
      }

      unusedFiles = withContext(Dispatchers.IO) { prepareFiles(filesDir) }

      webView.settings.javaScriptEnabled = true
      webView.settings.domStorageEnabled = true
      webView.settings.builtInZoomControls = true
      webView.settings.displayZoomControls = false
      webView.webViewClient = SitePageClient()
      webView.webChromeClient = SitePageChromeClient()
      setupCookies()
      webView.loadUrl(page.url.toString())

      return coroutineScope {
        pageScope = this
        launch {
          while (true) {
            delay(POLL_INTERVAL_MS)
            checkPostedWithoutReload()
          }
        }

        result.await().also {
          pageScope = null
          coroutineContext.cancelChildren()
        }
      }
    } finally {
      openedPagesCount.decrementAndGet()
      filesDir.deleteRecursively()
    }
  }

  private fun prepareFiles(filesDir: File): List<Uri> {
    return page.files.mapIndexed { index, postFile ->
      // The site sees the name of the file, so use the one the user has chosen
      val file = File(filesDir, "$index/${SitePostPage.sanitizeFileName(postFile.name)}")
      postFile.file.copyTo(file, overwrite = true)

      return@mapIndexed FileProvider.getUriForFile(AndroidUtils.appContext, AndroidUtils.appFileProvider, file)
    }
  }

  /**
   * The user has already chosen to send these files to this site. Only the main frame gets them.
   * */
  private suspend fun attachFiles() {
    val files = page.files
    if (files.sumOf { postFile -> postFile.file.length() } > MAX_ATTACHED_SIZE) {
      onMessage(getString(R.string.flow_captcha_attach_files_manually))
      return
    }

    val attached = try {
      files.forEachIndexed { index, postFile -> sendFileToPage(index, postFile.file) }

      val names = files.map { postFile -> SitePostPage.sanitizeFileName(postFile.name) }
      val mimeTypes = names.map { name ->
        val extension = name.substringAfterLast('.', "").lowercase()
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
      }
      evaluate(SitePostPage.attachFilesScript(names, mimeTypes)) && filesAreAttached(names.size)
    } catch (error: IOException) {
      Logger.e(TAG, "Failed to attach the files", error)
      false
    }

    if (!attached) {
      onMessage(getString(R.string.flow_captcha_attach_files_manually))
    }
  }

  private suspend fun filesAreAttached(count: Int): Boolean {
    repeat(ATTACH_CHECKS) {
      if (evaluate(SitePostPage.filesAttachedScript(count))) {
        return true
      }
      delay(POLL_INTERVAL_MS)
    }

    return false
  }

  private suspend fun sendFileToPage(index: Int, file: File) {
    withContext(Dispatchers.IO) { file.inputStream() }.use { stream ->
      val buffer = ByteArray(FILE_PART_SIZE)
      while (true) {
        val part = withContext(Dispatchers.IO) {
          val size = stream.read(buffer)
          if (size <= 0) null else Base64.encodeToString(buffer, 0, size, Base64.NO_WRAP)
        }

        if (part == null) {
          return
        }
        if (!evaluate(SitePostPage.filePartScript(index, part))) {
          throw IOException("The page was changed")
        }
      }
    }
  }

  private suspend fun evaluate(script: String): Boolean {
    if (!isSitePage(webView.url)) {
      return false
    }

    val scriptResult = CompletableDeferred<Boolean>()
    webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, script)) { value -> scriptResult.complete(value == "true") }
    return scriptResult.await()
  }

  private fun setupCookies() {
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    // Captchas are shown in iframes
    cookieManager.setAcceptThirdPartyCookies(webView, true)

    val url = page.url.toString()
    if (cookieManager.getCookie(url)?.contains(CloudFlareInterceptor.COOKIE_CF_CLEARANCE) == true) {
      return
    }

    CookieBuilder(page.cookies).cookieParts().forEach { cookie ->
      cookieManager.setCookie(url, "${cookie.key}=${cookie.value}; Path=/; Secure; HttpOnly")
    }
  }

  private fun checkPostedWithoutReload() {
    if (lastBackgroundPostTime == 0L || !isSitePage(webView.url)) {
      return
    }

    webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, SitePostPage.POSTED_NO_SCRIPT)) { value ->
      val postNo = value?.trim('"')?.toLongOrNull()
      if (postNo == null || postNo <= 0L) {
        return@evaluateJavascript
      }

      val threadNo = page.threadNo.takeIf { threadNo -> threadNo > 0L } ?: postNo
      result.complete(SitePostPage.Result(threadNo, postNo))
    }
  }

  private fun isSitePage(url: String?): Boolean {
    return url?.toHttpUrlOrNull()?.let { isSitePage(it) } == true
  }

  private fun isSitePage(url: HttpUrl): Boolean {
    return url.scheme == page.url.scheme && url.host == page.url.host && url.port == page.url.port
  }

  private inner class SitePageClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
      return request.isForMainFrame && shouldBlock(request.url.toString())
    }

    @Deprecated("Android 6 doesn't call the one above")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
      // It's not possible to know whether it's the main frame
      return false
    }

    private fun shouldBlock(url: String): Boolean {
      if (isSitePage(url)) {
        return false
      }

      onNavigationBlocked(Uri.parse(url).host ?: url.take(32))
      return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
      if (request.method.equals("POST", ignoreCase = true)
        && request.url.host == page.url.host
        && request.url.path?.endsWith("/post.php") == true
      ) {
        if (request.isForMainFrame) {
          formSubmitted = true
        } else {
          lastBackgroundPostTime = SystemClock.elapsedRealtime()
        }
      }

      return null
    }

    // shouldOverrideUrlLoading() is not called for POST requests and everything on Android 6
    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
      attachJob?.cancel()

      if (url != ABOUT_BLANK && shouldBlock(url)) {
        view.stopLoading()
        // Must not be called from inside of the callback
        view.post { if (!result.isCompleted) view.loadUrl(page.url.toString()) }
      }
    }

    override fun onPageFinished(view: WebView, url: String) {
      if (!isSitePage(url)) {
        return
      }

      CookieManager.getInstance().getCookie(page.url.toString())?.let { cookies -> page.onCookies(cookies) }

      // Only the first page after sending counts, the user may open any other post if there was an error
      val sentByForm = formSubmitted
      formSubmitted = false

      val posted = url.toHttpUrlOrNull()
        ?.let { page.parsePostedUrl(it) }
        ?.takeIf { posted -> posted.postNo > 0L }
      if (posted != null && (sentByForm || isOpenedByNewThread(posted))) {
        result.complete(posted)
        return
      }

      val script = SitePostPage.fillFormScript(
        fields = page.fields,
        spoiler = page.spoiler,
        hasFiles = page.files.isNotEmpty(),
        boardCode = page.boardCode,
        threadNo = page.threadNo,
        formActions = page.formActions,
        checkboxes = page.checkboxes
      )
      view.evaluateJavascript(SitePostPage.onlyOnSite(page.url, script)) { filled ->
        if (filled == "true" && page.files.isNotEmpty()) {
          attachJob?.cancel()
          attachJob = pageScope?.launch { attachFiles() }
        }
      }
    }

    // The page is also opened by its scripts after creating a thread without reloading
    private fun isOpenedByNewThread(posted: SitePostPage.Result): Boolean {
      return page.threadNo <= 0L
        && posted.threadNo == posted.postNo
        && lastBackgroundPostTime > 0L
        && SystemClock.elapsedRealtime() - lastBackgroundPostTime < NEW_THREAD_REDIRECT_TIME_MS
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
      result.completeExceptionally(IOException("WebView crashed"))
      return true
    }
  }

  private inner class SitePageChromeClient : WebChromeClient() {
    override fun onShowFileChooser(
      webView: WebView,
      filePathCallback: ValueCallback<Array<Uri>>,
      fileChooserParams: FileChooserParams
    ): Boolean {
      if (unusedFiles.isEmpty() || !isSitePage(webView.url)) {
        filePathCallback.onReceiveValue(null)
        return true
      }

      val count = if (fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE) unusedFiles.size else 1
      val files = unusedFiles.take(count)

      // Any script or frame of the page can ask for the files, it's not possible to know which one it was
      confirmFiles(files.mapNotNull { file -> file.lastPathSegment }) { confirmed ->
        if (!confirmed) {
          filePathCallback.onReceiveValue(null)
          return@confirmFiles
        }

        filePathCallback.onReceiveValue(files.toTypedArray())
        // Start again when all of them were used, the user might be replacing them
        unusedFiles = unusedFiles - files.toSet() + files
      }

      return true
    }

    // The page must not be able to show dialogs on top of the app
    override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      // Vichan shows errors like this
      if (isSitePage(url)) {
        onMessage(message.orEmpty().take(MAX_MESSAGE_LENGTH))
      }

      result.confirm()
      return true
    }

    override fun onJsConfirm(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      result.cancel()
      return true
    }

    override fun onJsPrompt(view: WebView, url: String, message: String?, default: String?, result: JsPromptResult): Boolean {
      result.cancel()
      return true
    }

    override fun onJsBeforeUnload(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      result.confirm()
      return true
    }
  }

  companion object {
    private const val TAG = "SitePostPageLoader"
    private const val MAX_ATTACHED_SIZE = 32L * 1024 * 1024
    private const val FILE_PART_SIZE = 768 * 1024
    private const val ATTACH_CHECKS = 10
    private const val POLL_INTERVAL_MS = 1000L
    private const val NEW_THREAD_REDIRECT_TIME_MS = 15_000L
    private const val MAX_MESSAGE_LENGTH = 300
    private const val FILES_DIR_PREFIX = "post_"
    private const val ABOUT_BLANK = "about:blank"

    private val openedPagesCount = AtomicInteger(0)

    val isPageOpened: Boolean
      get() = openedPagesCount.get() > 0
  }
}
