package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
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
  private val nativeForm: NativeForm,
  private val onMessage: (String) -> Unit,
  private val onLoading: () -> Unit,
  private val onContentHeight: (heightDp: Int?) -> Unit,
  private val onNavigationBlocked: (String) -> Unit
) {
  private val report = SitePageReport()
  private val result = CompletableDeferred<SitePostPage.Result>()
  private var unusedFiles = listOf<Uri>()
  private var pageScope: CoroutineScope? = null
  private var attachJob: Job? = null
  private var pageSendJob: Job? = null

  private var pageOnly = page.onlyOnPage
  private var filesState = if (page.files.isEmpty()) FilesState.Added else FilesState.Waiting
  private var shownImageId: String? = null
  private var sentAt = 0L
  private var isSendClicked = false
  private var sendMessage: String? = null
  private var sendRequest = SitePostForm.PostRequest.NotSent
  private var sendStateSince = 0L
  private var sentWithoutCaptcha = false
  private var siteError: String? = null
  private var stateSince = 0L
  private var prevState: SitePostForm? = null
  private var pageFinished = false
  private var formFilled = false
  private var rejectedPagesCount = 0
  private var isCaptchaInApp = page.captchaInApp
  private var solvedCaptcha: Map<String, String>? = null
  private var filledAt = 0L
  private var finishedAt = 0L
  private var blockedPagesCount = 0
  private var startedPagesCount = 0
  private var isCheckedByCloudFlare = false

  // Are changed on a background thread
  @Volatile
  private var formSubmitted = false
  @Volatile
  private var lastBackgroundPostTime = 0L

  /**
   * The page is visible, so it shows the errors by itself
   * */
  fun sendFromPage() {
    if (pageSendJob?.isActive == true) {
      return
    }

    pageSendJob = pageScope?.launch {
      onMessage(getString(R.string.flow_captcha_sending))

      repeat(MAX_PAGE_SEND_CLICKS) {
        if (!clickSend(canClick = { true })) {
          onMessage(getString(R.string.flow_captcha_use_button_of_page))
          return@launch
        }

        when (awaitSentFromPage()) {
          SitePostForm.ClickResult.Sent -> {
            onMessage(getString(R.string.flow_captcha_send_clicked))
            return@launch
          }
          SitePostForm.ClickResult.Blocked -> {
            onMessage(getString(R.string.flow_captcha_not_sent))
            return@launch
          }
          // Soyjak.st only checks the browser again when the button is clicked for the first time after a challenge
          SitePostForm.ClickResult.NotSent -> Unit
        }
      }

      onMessage(getString(R.string.flow_captcha_not_sent))
    }
  }

  private suspend fun awaitSentFromPage(): SitePostForm.ClickResult {
    val clickedAt = SystemClock.elapsedRealtime()

    while (SystemClock.elapsedRealtime() - clickedAt < PAGE_SEND_WAIT_TIME_MS) {
      delay(POLL_INTERVAL_MS)

      val clickResult = SitePostForm.parseClickResult(evaluateForString(SitePostForm.CLICK_RESULT_SCRIPT))
      // The script knows nothing about forms that are sent by opening another page
      if (formSubmitted || lastBackgroundPostTime >= clickedAt || clickResult == SitePostForm.ClickResult.Sent) {
        return SitePostForm.ClickResult.Sent
      }
      if (clickResult == SitePostForm.ClickResult.Blocked) {
        return clickResult
      }
    }

    return if (isPageNeeded()) SitePostForm.ClickResult.Blocked else SitePostForm.ClickResult.NotSent
  }

  suspend fun createReport(): String = withContext(Dispatchers.Main) {
    val pageState = evaluateForString(SitePostPage.REPORT_SCRIPT) ?: "not on the site"
    val webViewPackage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WebView.getCurrentWebViewPackage() else null
    report.create(webViewPackage?.versionName, pageState)
  }

  fun toggleWholePage() {
    if (isSitePage(webView.url)) {
      webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, SitePostPage.TOGGLE_WHOLE_PAGE_SCRIPT), null)
    }
  }

  /**
   * @param message is why the page has to be used
   * */
  fun usePage(message: String?) {
    report.add("only the page is used, finished: $pageFinished, filled: $formFilled, files: $filesState")
    pageOnly = true
    isCaptchaInApp = false
    showCheck(false)
    nativeForm.showPage(message)
  }

  private fun showCheck(isShown: Boolean) {
    if (page.captchaInApp && isSitePage(webView.url)) {
      webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, SitePostPage.showCheckScript(isShown)), null)
    }
  }

  /**
   * Asks the page for a new captcha. The page is shown while the user has to do something there (like the check of
   * CloudFlare) and hidden again once there is a captcha that the app can show.
   * */
  suspend fun awaitCaptcha(): String = withContext(Dispatchers.Main) {
    var waitingSince = SystemClock.elapsedRealtime()
    var requestedPage = 0
    var isPageShown = false
    var checkedPage = 0
    var prevRequest: String? = null

    while (isCaptchaInApp) {
      var captcha: SitePostPage.PageCaptcha? = null

      if (requestedPage != startedPagesCount) {
        val currentPage = startedPagesCount
        val request = if (formFilled) evaluateForString(SitePostPage.REQUEST_CAPTCHA_SCRIPT)?.trim('"') else null
        if (request != prevRequest) {
          prevRequest = request
          report.add("captcha request: $request")
        }
        if (request == SitePostPage.CAPTCHA_REQUESTED) {
          requestedPage = currentPage
          isCheckedByCloudFlare = false
          waitingSince = SystemClock.elapsedRealtime()
        }
      } else {
        captcha = SitePostPage.parseCaptcha(evaluateForString(SitePostPage.CAPTCHA_SCRIPT))
        if (captcha?.isSupported == true && isCaptchaInApp) {
          report.add("captcha received: ${captcha.names}")
          if (isPageShown) {
            showCheck(false)
            nativeForm.hidePage()
          }
          return@withContext captcha.json
        }
      }

      val now = SystemClock.elapsedRealtime()
      val isPageNeeded = when {
        captcha != null -> true
        formFilled -> {
          now - maxOf(waitingSince, filledAt) > (if (isCheckedByCloudFlare) SHOW_CHECK_AFTER_MS else SHOW_PAGE_AFTER_MS)
        }
        // There is something else instead of the form
        pageFinished -> now - finishedAt > NO_FORM_TIME_MS
        // Nothing to see there yet
        else -> now - waitingSince > PAGE_LOAD_TIME_MS
      }
      if (isPageNeeded && !isPageShown && isCaptchaInApp) {
        report.add("the page is shown, finished: $pageFinished, filled: $formFilled, " +
          "requested: ${requestedPage == startedPagesCount}, captcha: ${captcha?.names}")
        isPageShown = true
        nativeForm.showPage(getString(R.string.flow_captcha_page_check))
      }
      // The page may already be shown because it was loading for too long
      val isCheckNeeded = isPageNeeded && captcha == null && requestedPage == startedPagesCount
      if (isCheckNeeded && isCaptchaInApp && checkedPage != startedPagesCount) {
        checkedPage = startedPagesCount
        report.add("the check is shown, CloudFlare: $isCheckedByCloudFlare")
        showCheck(true)
        nativeForm.showPage(getString(R.string.flow_captcha_cloudflare_check))
      }

      delay(FAST_FORM_INTERVAL_MS)
    }

    throw IOException(getString(R.string.flow_captcha_page_needed))
  }

  /**
   * @param captcha names and values of the inputs with the solution
   * */
  fun sendCaptcha(captcha: Map<String, String>) {
    solvedCaptcha = captcha
  }

  fun tapImage(x: Float, y: Float) {
    pageScope?.launch { evaluate(SitePostForm.tapImageScript(x, y)) }
  }

  fun requestNewCaptcha() {
    pageScope?.launch {
      siteError = null
      shownImageId = null
      nativeForm.showMessage(getString(R.string.flow_captcha_loading))
      evaluate(SitePostForm.REQUEST_CAPTCHA_SCRIPT)
    }
  }

  fun send(captchaText: String?) {
    if (sentAt > 0L) {
      return
    }

    sentAt = SystemClock.elapsedRealtime()
    sendMessage = null
    sendRequest = SitePostForm.PostRequest.NotSent
    sendStateSince = sentAt
    isSendClicked = false
    siteError = null
    nativeForm.showMessage(getString(R.string.flow_captcha_sending))

    val sendingSince = sentAt
    pageScope?.launch {
      val entered = captchaText == null || evaluate(SitePostForm.enterTextScript(captchaText))
      val clicked = entered && clickSend(canClick = { sentAt == sendingSince && !pageOnly })
      if (sentAt != sendingSince || pageOnly) {
        return@launch
      }

      if (clicked) {
        isSendClicked = true
        // Messages from before that have nothing to do with the post
        sendMessage = null
        sendStateSince = SystemClock.elapsedRealtime()
      } else {
        sentAt = 0L
        usePage(getString(R.string.flow_captcha_page_needed))
      }
    }
  }

  /**
   * @param canClick is checked while waiting, the user may have opened the page in the meantime
   * */
  private suspend fun clickSend(canClick: () -> Boolean): Boolean {
    val startTime = SystemClock.elapsedRealtime()

    while (canClick() && SystemClock.elapsedRealtime() - startTime < SEND_BUTTON_WAIT_TIME_MS) {
      val clicked = evaluateForString(SitePostForm.SEND_SCRIPT)?.trim('"')
      if (clicked != SitePostForm.SEND_BUTTON_DISABLED) {
        return clicked == "true"
      }
      delay(FORM_INTERVAL_MS)
    }

    return false
  }

  /**
   * Nothing happens when it's already filled
   * */
  private fun fillForm(onlyWhen: String = "true", onFilled: (Boolean) -> Unit = {}) {
    val script = SitePostPage.fillFormScript(
      fields = page.fields,
      spoiler = page.spoiler,
      hasFiles = page.files.isNotEmpty(),
      boardCode = page.boardCode,
      threadNo = page.threadNo,
      formActions = page.formActions,
      checkboxes = page.checkboxes,
      form = page.form,
      // The site may not like how the page was changed
      onlyForm = rejectedPagesCount <= 1
    )
    webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, "if ($onlyWhen) { $script }")) { result ->
      val filled = result == "true"
      onFilled(filled)

      if (filled) {
        formFilled = true
        filledAt = SystemClock.elapsedRealtime()
        report.add("form filled")
        if (page.files.isNotEmpty()) {
          attachJob?.cancel()
          attachJob = pageScope?.launch { attachFiles() }
        }
      }
    }
  }

  /**
   * It takes a while until everything on the page is loaded, but most sites only need the form
   * */
  private suspend fun updatePageForm() {
    if (!formFilled && !formSubmitted && isSitePage(webView.url)) {
      fillForm(onlyWhen = if (page.form.sentByOwnButton) SitePostPage.IS_PAGE_READY else SitePostPage.IS_FORM_READY)
    }
    if (!page.form.sentByOwnButton) {
      solvedCaptcha?.let { captcha -> sendWithCaptcha(captcha) }
      return
    }

    // Nothing on the page is clicked by the app, not even the button that shows the captcha
    val now = SystemClock.elapsedRealtime()
    if (formFilled) {
      updateContentHeight()
      reloadRejectedPage()
    } else if (pageFinished && now - finishedAt > NO_FORM_WAIT_TIME_MS) {
      // Something else (like the check of CloudFlare) that the user has to see
      onContentHeight(null)
    }
  }

  private suspend fun updateContentHeight() {
    val height = evaluateForString(SitePostPage.CONTENT_HEIGHT_SCRIPT)?.toIntOrNull()?.takeIf { height -> height > 0 }
    onContentHeight(height)
  }

  /**
   * Is only done once, a captcha can't be used again
   * */
  private suspend fun sendWithCaptcha(captcha: Map<String, String>) {
    if (!isCaptchaInApp || !formFilled || filesState == FilesState.Waiting) {
      return
    }

    solvedCaptcha = null
    if (filesState == FilesState.Failed) {
      usePage(getString(R.string.flow_captcha_attach_files_manually))
      return
    }
    if (!evaluate(SitePostPage.captchaScript(captcha)) || !clickSend(canClick = { isCaptchaInApp })) {
      usePage(null)
      return
    }

    pageSendJob?.cancel()
    pageSendJob = pageScope?.launch {
      delay(PAGE_SEND_WAIT_TIME_MS)
      if (formSubmitted) {
        // It may still be uploading
        delay(SEND_TIMEOUT_MS)
      }
      report.add("no answer, submitted: $formSubmitted")
      usePage(if (formSubmitted) getString(R.string.flow_captcha_no_answer) else null)
    }
  }

  /**
   * The site never accepts such a page anymore. It's only loaded again, the user has to send the post.
   * */
  private suspend fun reloadRejectedPage() {
    if (rejectedPagesCount >= MAX_REJECTED_PAGES || !evaluate(SitePostPage.IS_PAGE_REJECTED_SCRIPT)) {
      return
    }

    rejectedPagesCount++
    val state = evaluateForString(SitePostForm.STATE_SCRIPT)?.take(100)
    val time = SystemClock.elapsedRealtime() - filledAt
    report.add("the site has rejected the page, count: $rejectedPagesCount, time: $time, " +
      "files: ${page.files.size}, filesState: $filesState, form: $state")
    onMessage(getString(R.string.flow_captcha_page_rejected))
    webView.loadUrl(page.url.toString())
  }

  private suspend fun updateNativeForm() {
    val now = SystemClock.elapsedRealtime()

    if (sentAt > 0L) {
      updateSending()
      return
    }

    val state = SitePostForm.parseState(evaluateForString(SitePostForm.STATE_SCRIPT))
    if (pageOnly || sentAt > 0L) {
      return
    }

    if (state != prevState) {
      prevState = state
      stateSince = now
    }
    val stateTime = now - stateSince

    if (state != SitePostForm.NotLoaded && state != SitePostForm.NeedsPage) {
      nativeForm.hidePage()

      if (filesState == FilesState.Failed) {
        usePage(getString(R.string.flow_captcha_attach_files_manually))
        return
      }
      if (filesState == FilesState.Waiting) {
        nativeForm.showMessage(getString(R.string.flow_captcha_adding_files))
        return
      }
    }

    when (state) {
      SitePostForm.NotLoaded -> {
        if (stateTime > (if (pageFinished) NO_FORM_TIME_MS else PAGE_LOAD_TIME_MS)) {
          nativeForm.showPage(null)
        }
      }
      SitePostForm.NeedsPage -> nativeForm.showPage(getString(R.string.flow_captcha_page_needed))
      SitePostForm.NoCaptcha -> {
        // The page needs some time to find out whether there has to be a captcha
        if (stateTime > NO_CAPTCHA_TIME_MS) {
          if (sentWithoutCaptcha) {
            usePage(siteError)
          } else {
            sentWithoutCaptcha = true
            send(null)
          }
        }
      }
      SitePostForm.CaptchaNotRequested -> {
        nativeForm.showMessage(getString(R.string.flow_captcha_loading))
        evaluate(SitePostForm.REQUEST_CAPTCHA_SCRIPT)
      }
      SitePostForm.CaptchaLoading -> {
        if (stateTime > CAPTCHA_LOAD_TIME_MS) {
          usePage(getString(R.string.flow_captcha_page_needed))
        }
      }
      is SitePostForm.Captcha -> showCaptcha(state)
    }
  }

  private suspend fun updateSending() {
    val sendingSince = sentAt
    val state = SitePostForm.parseSendState(evaluateForString(SitePostForm.TAKE_SEND_STATE_SCRIPT))
    if (sentAt != sendingSince || pageOnly) {
      return
    }

    // The script knows nothing about requests of other frames and pages
    val isSentByOther = lastBackgroundPostTime >= sentAt || formSubmitted
    val request = if (state.request == SitePostForm.PostRequest.NotSent && isSentByOther) {
      SitePostForm.PostRequest.Pending
    } else {
      state.request
    }

    state.message?.let { message -> onMessageWhileSending(message) }
    if (request != sendRequest) {
      sendRequest = request
      sendStateSince = SystemClock.elapsedRealtime()
    }

    if (request == SitePostForm.PostRequest.NotSent && isPageNeeded()) {
      // Nothing is sent until CloudFlare has checked the browser, the page is shown because of the state of the form
      sentAt = 0L
      return
    }

    if (!isSendClicked && request == SitePostForm.PostRequest.NotSent) {
      // Still waiting for the button
      return
    }

    val now = SystemClock.elapsedRealtime()
    when (val sendResult = SitePostForm.sendResult(request, sendMessage, state.error, now - sendStateSince)) {
      SitePostForm.SendResult.Waiting -> {
        val timeout = if (state.request == SitePostForm.PostRequest.Pending) UPLOAD_TIMEOUT_MS else SEND_TIMEOUT_MS
        if (now - sentAt > timeout) {
          onNoAnswer(sendMessage)
        }
      }
      is SitePostForm.SendResult.Failed -> {
        onSiteError(sendResult.message ?: getString(R.string.flow_captcha_post_rejected))
      }
      is SitePostForm.SendResult.Unknown -> onNoAnswer(sendResult.message)
    }
  }

  private suspend fun isPageNeeded(): Boolean {
    return SitePostForm.parseState(evaluateForString(SitePostForm.STATE_SCRIPT)) == SitePostForm.NeedsPage
  }

  private fun onMessageWhileSending(message: String) {
    if (message != sendMessage) {
      sendMessage = message
      sendStateSince = SystemClock.elapsedRealtime()
    }
  }

  /**
   * It must not be sent again without the user knowing
   * */
  private fun onNoAnswer(message: String?) {
    sentAt = 0L
    val siteText = message?.let { text -> getString(R.string.flow_captcha_site_says, text) }
    usePage(listOfNotNull(siteText, getString(R.string.flow_captcha_no_answer)).joinToString(separator = "\n\n"))
  }

  private suspend fun showCaptcha(captcha: SitePostForm.Captcha) {
    if (captcha.imageId == shownImageId) {
      return
    }

    val image = SitePostForm.parseImage(evaluateForString(SitePostForm.IMAGE_SCRIPT))
    if (sentAt > 0L || pageOnly) {
      return
    }

    val siteText = listOfNotNull(siteError, captcha.hint.takeIf { it.isNotEmpty() }).joinToString(separator = "\n")
    // It must not look like the app wants something from the user
    val message = if (siteText.isEmpty()) "" else getString(R.string.flow_captcha_site_says, siteText)
    if (image == null || !nativeForm.showCaptcha(image, message)) {
      usePage(getString(R.string.flow_captcha_page_needed))
      return
    }
    shownImageId = captcha.imageId
  }

  private fun onSiteError(message: String) {
    if (pageOnly) {
      // It must not look like the app wants something from the user
      onMessage(getString(R.string.flow_captcha_site_says, message))
      return
    }

    val wasSent = sentAt > 0L
    sentAt = 0L
    siteError = message
    shownImageId = null
    if (wasSent && WRONG_CAPTCHA_REGEX.containsMatchIn(message)) {
      pageScope?.launch { evaluate(SitePostForm.REQUEST_CAPTCHA_SCRIPT) }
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
        launch {
          while (true) {
            delay(if (page.onlyOnPage && !formFilled) FAST_FORM_INTERVAL_MS else FORM_INTERVAL_MS)
            if (page.onlyOnPage) {
              updatePageForm()
            } else {
              updateNativeForm()
            }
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
      onFilesNotAttached()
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
      report.add("files not attached")
      false
    }

    if (attached) {
      filesState = FilesState.Added
    } else {
      onFilesNotAttached()
    }
  }

  private fun onFilesNotAttached() {
    filesState = FilesState.Failed
    if (pageOnly) {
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

  private suspend fun evaluate(script: String): Boolean = evaluateForString(script) == "true"

  private suspend fun evaluateForString(script: String): String? {
    if (!isSitePage(webView.url)) {
      return null
    }

    val scriptResult = CompletableDeferred<String?>()
    webView.evaluateJavascript(SitePostPage.onlyOnSite(page.url, script)) { value -> scriptResult.complete(value) }
    // Is never called when the page is changed at the same time
    return withTimeoutOrNull(SCRIPT_TIMEOUT_MS) { scriptResult.await() }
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
    return url?.toHttpUrlOrNull()?.let { page.isSitePage(it) } == true
  }

  private fun isAnswerPage(url: String?): Boolean {
    return url?.toHttpUrlOrNull()?.let { page.isAnswerPage(it) } == true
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
      if (isSitePage(url) || isAnswerPage(url)) {
        return false
      }

      onNavigationBlocked(Uri.parse(url).host ?: url.take(32))
      return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
      // Nobody sees the images of the thread. All others are needed, CloudFlare uses some to check the browser.
      if (page.captchaInApp && request.url.host == THREAD_IMAGES_HOST) {
        return WebResourceResponse("image/jpeg", null, ByteArrayInputStream(ByteArray(0)))
      }

      if (request.method.equals("POST", ignoreCase = true)
        && request.url.toString().toHttpUrlOrNull()?.let { url -> page.isPostRequest(url) } == true
      ) {
        report.add("post is sent, main frame: ${request.isForMainFrame}")
        if (request.isForMainFrame) {
          formSubmitted = true
        } else if (listOf("Origin", "Referer").all { name -> page.isSentBySite(request.requestHeaders[name]) }) {
          // Ads can send requests like that too
          lastBackgroundPostTime = SystemClock.elapsedRealtime()
        }
      }

      return null
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
      val mitigated = errorResponse.responseHeaders.orEmpty().entries
        .firstOrNull { (name, _) -> name.equals("cf-mitigated", ignoreCase = true) }?.value
      isCheckedByCloudFlare = isCheckedByCloudFlare || (mitigated != null && isAnswerPage(request.url.toString()))
      report.add("http ${errorResponse.statusCode} ${SitePageReport.shortUrl(request.url)}, CloudFlare: $mitigated")
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
      report.add("failed ${SitePageReport.shortUrl(request.url)}, code: ${error.errorCode}")
    }

    // shouldOverrideUrlLoading() is not called for POST requests and everything on Android 6
    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
      startedPagesCount++
      report.add("page started ${SitePageReport.shortUrl(url)}")
      attachJob?.cancel()
      filesState = if (page.files.isEmpty()) FilesState.Added else FilesState.Waiting
      shownImageId = null
      pageFinished = false
      formFilled = false
      filledAt = 0L
      onLoading()

      if (url != ABOUT_BLANK && shouldBlock(url)) {
        view.stopLoading()

        // The page would do it again and again
        blockedPagesCount++
        if (blockedPagesCount > MAX_BLOCKED_PAGES) {
          val host = Uri.parse(url).host.orEmpty()
          result.completeExceptionally(IOException(getString(R.string.flow_captcha_navigation_blocked, host)))
          return
        }

        // Must not be called from inside of the callback
        view.post { if (!result.isCompleted) view.loadUrl(page.url.toString()) }
      }
    }

    override fun onPageFinished(view: WebView, url: String) {
      report.add("page finished ${SitePageReport.shortUrl(url)}")
      if (isAnswerPage(url)) {
        checkAnswer(view)
        return
      }
      if (!isSitePage(url)) {
        return
      }

      CookieManager.getInstance().getCookie(page.url.toString())?.let { cookies -> page.onCookies(cookies) }

      pageFinished = true
      finishedAt = SystemClock.elapsedRealtime()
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
      if (sentByForm) {
        // There is the error of the site instead of the form
        sentAt = 0L
      }

      fillForm { filled ->
        if (sentByForm && filled && !pageOnly) {
          // Neither an error nor the post, it must not be sent again without the user knowing
          usePage(getString(R.string.flow_captcha_no_answer))
        }
      }
    }

    /**
     * Something else (like the check of CloudFlare) is left to the user, it's visible
     * */
    private fun checkAnswer(view: WebView) {
      val answerUrl = page.form.url
        ?: return
      if (!formSubmitted || view.url?.toHttpUrlOrNull()?.let { url -> page.isPostRequest(url) } != true) {
        return
      }

      view.evaluateJavascript(SitePostPage.onlyOnSite(answerUrl, SitePostPage.ANSWER_SCRIPT)) { json ->
        when (val answer = SitePostPage.parseAnswer(json)) {
          is SitePostPage.Answer.Posted -> {
            if (page.isExpectedAnswer(answer.result)) {
              result.complete(answer.result)
            }
          }
          is SitePostPage.Answer.Error -> {
            formSubmitted = false
            // Its messages would replace the error
            pageSendJob?.cancel()
            val message = getString(R.string.flow_captcha_site_says, SitePostForm.cleanError(answer.message))
            report.add("the site has rejected the post: ${SitePageReport.cleanMessage(answer.message)}")
            if (isCaptchaInApp && !IP_BLOCKED_REGEX.containsMatchIn(answer.message)) {
              // The new captcha must come from the new page
              formFilled = false
              pageFinished = false
              nativeForm.onCaptchaRejected(message)
            } else {
              usePage(message)
            }
            // There is no form next to the error
            if (!result.isCompleted) {
              view.loadUrl(page.url.toString())
            }
          }
          SitePostPage.Answer.Unknown -> {
            report.add("unknown answer")
            if (isCaptchaInApp) {
              pageSendJob?.cancel()
              usePage(getString(R.string.flow_captcha_page_needed))
            }
          }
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

    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
      if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
        report.add("script error: ${SitePageReport.cleanMessage(message.message())}")
      }
      return true
    }

    // The page must not be able to show dialogs on top of the app
    override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      // Vichan shows errors like this
      if (isSitePage(url)) {
        val text = SitePostForm.cleanError(message.orEmpty())
        report.add("alert: ${SitePageReport.cleanMessage(text)}")
        if (sentAt > 0L && !pageOnly) {
          onMessageWhileSending(text)
        } else {
          onSiteError(text)
        }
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

  private enum class FilesState { Waiting, Added, Failed }

  /**
   * Is shown instead of the page for as long as nothing on the page is needed
   * */
  interface NativeForm {
    /**
     * Another captcha has to be solved
     * */
    fun onCaptchaRejected(message: String) = Unit

    fun showPage(message: String?)
    fun hidePage()
    fun showMessage(text: String)

    /**
     * @return false if [base64Image] is not an image
     * */
    fun showCaptcha(base64Image: String, message: String): Boolean
  }

  companion object {
    private const val TAG = "SitePostPageLoader"
    private const val MAX_ATTACHED_SIZE = 32L * 1024 * 1024
    private const val FILE_PART_SIZE = 768 * 1024
    private const val ATTACH_CHECKS = 10
    private const val POLL_INTERVAL_MS = 1000L
    private const val FAST_FORM_INTERVAL_MS = 150L
    private const val FORM_INTERVAL_MS = 400L
    private const val MAX_PAGE_SEND_CLICKS = 2
    private const val PAGE_SEND_WAIT_TIME_MS = 4_000L
    private const val SCRIPT_TIMEOUT_MS = 15_000L
    private const val PAGE_LOAD_TIME_MS = 30_000L

    private const val SHOW_PAGE_AFTER_MS = 12_000L

    // It usually needs nothing from the user and is done before that
    private const val SHOW_CHECK_AFTER_MS = 5_000L
    private const val NO_FORM_TIME_MS = 3_000L
    private const val NO_CAPTCHA_TIME_MS = 5_000L
    private const val CAPTCHA_LOAD_TIME_MS = 20_000L
    private const val SEND_TIMEOUT_MS = 90_000L
    private const val SEND_BUTTON_WAIT_TIME_MS = 25_000L
    private const val UPLOAD_TIMEOUT_MS = 300_000L
    private val WRONG_CAPTCHA_REGEX = Regex("captcha|verif", RegexOption.IGNORE_CASE)
    private val IP_BLOCKED_REGEX = Regex("ip range", RegexOption.IGNORE_CASE)
    private const val NEW_THREAD_REDIRECT_TIME_MS = 15_000L
    private const val MAX_BLOCKED_PAGES = 3
    private const val MAX_REJECTED_PAGES = 3
    private const val FILES_DIR_PREFIX = "post_"
    private const val THREAD_IMAGES_HOST = "i.4cdn.org"
    private const val ABOUT_BLANK = "about:blank"

    private const val NO_FORM_WAIT_TIME_MS = 1_000L

    private val openedPagesCount = AtomicInteger(0)

    val isPageOpened: Boolean
      get() = openedPagesCount.get() > 0
  }
}
