package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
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
  private val window: Window
) {
  private val report = SitePageReport()
  private val result = CompletableDeferred<SitePostPage.Result>()
  private var unusedFiles = listOf<Uri>()
  private var pageScope: CoroutineScope? = null
  private var attachJob: Job? = null
  private var pageSendJob: Job? = null

  private var filesState = if (page.files.isEmpty()) FilesState.Added else FilesState.Waiting
  private var pageFinished = false
  private var formFilled = false
  private var rejectedPagesCount = 0
  private var isCaptchaInApp = page.captchaInApp
  private var solvedCaptcha: Map<String, String>? = null
  private var filledAt = 0L
  private var isPollFilled = false

  // The user has already tapped the send button of the app, that counts for one tap on the button of the page
  private var ownSend = if (page.captchaInApp) OwnSend.Done else OwnSend.Waiting
  private var tappedAt = 0L
  private var popupShownAt = 0L
  private var sendNotBefore = 0L
  private var wasSentAgainOnPage = false
  private var startedAt = SystemClock.elapsedRealtime()
  private var finishedAt = 0L
  private var blockedPagesCount = 0
  private var startedPagesCount = 0
  private var isCheckedByCloudFlare = false

  // Are changed on a background thread
  @Volatile
  private var formSubmitted = false
  @Volatile
  private var lastBackgroundPostTime = 0L
  @Volatile
  private var lastSiteRequestTime = 0L

  /**
   * The page is visible, so it shows the errors by itself
   * */
  fun sendFromPage() {
    if (pageSendJob?.isActive == true) {
      return
    }

    pageSendJob = pageScope?.launch {
      window.showMessage(getString(R.string.flow_captcha_sending))
      // The post would be sent without them. When they can't be attached, then the user does it.
      while (formFilled && filesState == FilesState.Waiting) {
        delay(FAST_FORM_INTERVAL_MS)
      }
      val startTime = SystemClock.elapsedRealtime()
      if (!clickSend()) {
        window.showMessage(getString(R.string.flow_captcha_use_button_of_page))
        return@launch
      }

      delay(PAGE_SEND_WAIT_TIME_MS)
      val isSent = formSubmitted || lastBackgroundPostTime >= startTime
      val messageId = if (isSent) R.string.flow_captcha_send_clicked else R.string.flow_captcha_not_sent
      window.showMessage(getString(messageId))
    }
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
  private fun usePage(message: String?) {
    report.add("only the page is used, finished: $pageFinished, filled: $formFilled, files: $filesState")
    isCaptchaInApp = false
    showCheck(false)
    window.showPage(message)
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
            window.showCaptcha()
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
        window.showPage(getString(R.string.flow_captcha_page_check))
      }
      // The page may already be shown because it was loading for too long
      val isCheckNeeded = isPageNeeded && captcha == null && requestedPage == startedPagesCount
      if (isCheckNeeded && isCaptchaInApp && checkedPage != startedPagesCount) {
        checkedPage = startedPagesCount
        report.add("the check is shown, CloudFlare: $isCheckedByCloudFlare")
        showCheck(true)
        window.showPage(getString(R.string.flow_captcha_cloudflare_check))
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

  private suspend fun clickSend(): Boolean {
    val startTime = SystemClock.elapsedRealtime()

    while (SystemClock.elapsedRealtime() - startTime < SEND_BUTTON_WAIT_TIME_MS) {
      if (!page.captchaInApp) {
        val button = findSendButton()
        if (button.position != null) {
          tapPage(button.position)
          return true
        }
        if (button.isPopupShown) {
          return false
        }
        delay(FORM_INTERVAL_MS)
        continue
      }

      val result = evaluateForString(SitePostPage.SEND_SCRIPT)?.trim('"')
      if (result != SitePostPage.SEND_BUTTON_DISABLED) {
        return result == SitePostPage.SEND_BUTTON_CLICKED
      }
      delay(FORM_INTERVAL_MS)
    }

    return false
  }

  private suspend fun findSendButton(): SitePostPage.SendButton {
    return SitePostPage.parseSendButton(evaluateForString(SitePostPage.FIND_SEND_BUTTON_SCRIPT))
  }

  /**
   * Passes the tap of the user on
   * */
  private fun tapPage(position: Pair<Float, Float>) {
    val (x, y) = position.first * webView.width to position.second * webView.height
    // Both at once, otherwise it's a long press when the main thread is busy
    val upTime = SystemClock.uptimeMillis()
    val downTime = upTime - ViewConfiguration.getTapTimeout()
    report.add("the tap is passed on, since filled: ${SystemClock.elapsedRealtime() - filledAt}")

    dispatchTouch(downTime, downTime, MotionEvent.ACTION_DOWN, x, y)
    dispatchTouch(downTime, upTime, MotionEvent.ACTION_UP, x, y)
  }

  private fun dispatchTouch(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float) {
    val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
    event.source = InputDevice.SOURCE_TOUCHSCREEN
    webView.dispatchTouchEvent(event)
    event.recycle()
  }

  /**
   * The page is shown when the site wants something else (like a captcha) from the user. It's only sent again when the
   * site has rejected it because its own page was not ready.
   *
   * @return true while there is nothing to do for the user
   * */
  private suspend fun sendWithTapOfUser(): Boolean {
    val now = SystemClock.elapsedRealtime()

    when (ownSend) {
      OwnSend.Waiting -> {
        // The scripts of the site load other scripts, the post is rejected when one of them is not there yet
        val isLoading = now - filledAt < MAX_SITE_REQUESTS_WAIT_TIME_MS
          && (now - lastSiteRequestTime < SITE_REQUESTS_WAIT_TIME_MS || !evaluate(SitePostPage.IS_INTEGRITY_MODULE_READY_SCRIPT))
        if (filesState == FilesState.Waiting || isLoading || now < sendNotBefore) {
          return true
        }

        val button = findSendButton()
        val canBeSent = filesState == FilesState.Added && !button.isCaptchaShown && !button.isPopupShown
        if (canBeSent && button.position != null) {
          ownSend = OwnSend.Tapped
          tappedAt = now
          window.showMessage(getString(R.string.flow_captcha_sending))
          tapPage(button.position)
          return true
        }
        if (canBeSent && now - filledAt < SEND_BUTTON_WAIT_TIME_MS) {
          return true
        }
      }
      OwnSend.Tapped -> {
        val isSent = formSubmitted || lastBackgroundPostTime >= tappedAt
        val maxTime = if (isSent) SEND_TIMEOUT_MS else PAGE_SEND_WAIT_TIME_MS
        // The site may also show something unimportant before it answers
        if (!findSendButton().isPopupShown) {
          popupShownAt = 0L
        } else if (popupShownAt == 0L) {
          popupShownAt = now
        }
        val isPopupWaiting = popupShownAt != 0L && now - popupShownAt > POPUP_WAIT_TIME_MS
        if (now - tappedAt < maxTime && !isPopupWaiting) {
          return true
        }
      }
      OwnSend.Done -> return false
    }

    report.add("the user has to send it, own: $ownSend, files: $filesState")
    ownSend = OwnSend.Done
    if (filesState != FilesState.Failed) {
      window.showMessage(getString(R.string.flow_captcha_post_on_site))
    }
    return false
  }

  /**
   * Nothing happens when it's already filled
   * */
  private fun fillForm(onlyWhen: String = "true") {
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
      if (result == "true") {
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
   * It takes a while until everything on the page is loaded, 4chan only needs the form
   * */
  private suspend fun updateForm() {
    if (!formFilled && !formSubmitted && isSitePage(webView.url)) {
      fillForm(onlyWhen = if (page.captchaInApp) SitePostPage.IS_FORM_READY else SitePostPage.IS_PAGE_READY)
    }
    if (page.captchaInApp) {
      solvedCaptcha?.let { captcha -> sendWithCaptcha(captcha) }
      return
    }

    val now = SystemClock.elapsedRealtime()
    if (formFilled) {
      if (reloadRejectedPage() || !fillPoll() || sendWithTapOfUser()) {
        return
      }
      updateContentHeight()
    } else if (pageFinished && now - finishedAt > NO_FORM_WAIT_TIME_MS || now - startedAt > PAGE_LOAD_TIME_MS) {
      // Something else (like the check of CloudFlare) that the user has to see
      window.setPageHeight(null)
    }
  }

  /**
   * The user does it on the page when that's not possible, the post must not be sent without it
   *
   * @return false while it's not known yet
   * */
  private suspend fun fillPoll(): Boolean {
    val poll = page.poll
    if (poll == null || isPollFilled) {
      return true
    }

    isPollFilled = evaluate(SitePostPage.fillPollScript(poll))
    if (!isPollFilled && SystemClock.elapsedRealtime() - filledAt < POLL_WAIT_TIME_MS) {
      return false
    }

    if (!isPollFilled) {
      report.add("the poll can't be filled, page: ${evaluateForString(SitePostPage.REPORT_SCRIPT)}")
      isPollFilled = true
      ownSend = OwnSend.Done
      window.showMessage(getString(R.string.flow_captcha_fill_poll))
    }
    return true
  }

  private suspend fun updateContentHeight() {
    val height = evaluateForString(SitePostPage.CONTENT_HEIGHT_SCRIPT)?.toIntOrNull()?.takeIf { height -> height > 0 }
    window.setPageHeight(height)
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
    if (!evaluate(SitePostPage.captchaScript(captcha)) || !clickSend()) {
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
   * The post was not accepted because the site doesn't like its own page
   * */
  private suspend fun reloadRejectedPage(): Boolean {
    val rejection = evaluateForString(SitePostPage.REJECTION_SCRIPT)?.trim('"')
    if (rejectedPagesCount >= MAX_REJECTED_PAGES || rejection.isNullOrEmpty()) {
      return false
    }

    if (rejection == SitePostPage.REJECTION_NOT_READY && ownSend == OwnSend.Tapped && !wasSentAgainOnPage) {
      report.add("the page was not ready, page: ${evaluateForString(SitePostPage.REPORT_SCRIPT)}")
      wasSentAgainOnPage = true
      sendAgainAfter(SEND_AGAIN_ON_PAGE_AFTER_MS)
      evaluateForString(SitePostPage.CLOSE_REJECTION_SCRIPT)
      return true
    }

    rejectedPagesCount++
    val sendAgain = ownSend == OwnSend.Tapped && rejectedPagesCount == 1
    ownSend = OwnSend.Done
    val time = SystemClock.elapsedRealtime() - filledAt
    report.add("the site has rejected the page, count: $rejectedPagesCount, time: $time, " +
      "files: ${page.files.size}, filesState: $filesState, page: ${evaluateForString(SitePostPage.REPORT_SCRIPT)}")
    if (sendAgain) {
      sendAgainAfter(SEND_AGAIN_AFTER_MS)
    } else {
      window.showMessage(getString(R.string.flow_captcha_page_rejected))
    }
    webView.loadUrl(page.url.toString())
    return true
  }

  private fun sendAgainAfter(timeMs: Long) {
    ownSend = OwnSend.Waiting
    popupShownAt = 0L
    sendNotBefore = SystemClock.elapsedRealtime() + timeMs
    window.showMessage(getString(R.string.flow_captcha_page_not_ready))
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
            delay(if (formFilled) FORM_INTERVAL_MS else FAST_FORM_INTERVAL_MS)
            updateForm()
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
    window.showMessage(getString(R.string.flow_captcha_attach_files_manually))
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

      window.showMessage(getString(R.string.flow_captcha_navigation_blocked, Uri.parse(url).host ?: url.take(32)))
      return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
      // Nobody sees the images of the thread. All others are needed, CloudFlare uses some to check the browser.
      if (page.captchaInApp && request.url.host == THREAD_IMAGES_HOST) {
        return WebResourceResponse("image/jpeg", null, ByteArrayInputStream(ByteArray(0)))
      }

      val host = request.url.host.orEmpty()
      val isImage = request.requestHeaders["Accept"]?.startsWith("image/") == true
      if (!isImage && (host == page.url.host || host.endsWith(".${page.url.host}"))) {
        lastSiteRequestTime = SystemClock.elapsedRealtime()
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
      startedAt = SystemClock.elapsedRealtime()
      pageFinished = false
      formFilled = false
      isPollFilled = false
      filledAt = 0L
      if (ownSend == OwnSend.Tapped) {
        // It may have been sent
        ownSend = OwnSend.Done
      }
      window.onPageLoading()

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
      fillForm()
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
            val message = getString(R.string.flow_captcha_site_says, SitePostPage.cleanError(answer.message))
            report.add("the site has rejected the post: ${SitePageReport.cleanMessage(answer.message)}")
            if (isCaptchaInApp && !IP_BLOCKED_REGEX.containsMatchIn(answer.message)) {
              // The new captcha must come from the new page
              formFilled = false
              pageFinished = false
              window.onCaptchaRejected(message)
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
      window.confirmFiles(files.mapNotNull { file -> file.lastPathSegment }) { confirmed ->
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
        val source = "${SitePageReport.shortUrl(message.sourceId().orEmpty())}:${message.lineNumber()}"
        report.add("script error: ${SitePageReport.cleanMessage(message.message())} in $source")
      }
      return true
    }

    // The page must not be able to show dialogs on top of the app
    override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      // Vichan shows errors like this
      if (isSitePage(url)) {
        val text = SitePostPage.cleanError(message.orEmpty())
        report.add("alert: ${SitePageReport.cleanMessage(text)}")
        // It must not look like the app wants something from the user
        window.showMessage(getString(R.string.flow_captcha_site_says, text))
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

  private enum class OwnSend { Waiting, Tapped, Done }

  /**
   * Shows either the page or (4chan only) the captcha of the app
   * */
  interface Window {
    fun onPageLoading()
    fun showPage(message: String?)
    fun showCaptcha()

    /**
     * Another captcha has to be solved
     * */
    fun onCaptchaRejected(message: String)
    fun showMessage(text: String)

    /**
     * The page is ready to be used
     * @param heightDp null if everything on the page is needed
     * */
    fun setPageHeight(heightDp: Int?)
    fun confirmFiles(names: List<String>, onResult: (Boolean) -> Unit)
  }

  companion object {
    private const val TAG = "SitePostPageLoader"
    private const val MAX_ATTACHED_SIZE = 32L * 1024 * 1024
    private const val FILE_PART_SIZE = 768 * 1024
    private const val ATTACH_CHECKS = 10
    private const val POLL_INTERVAL_MS = 1000L
    private const val FAST_FORM_INTERVAL_MS = 150L
    private const val FORM_INTERVAL_MS = 400L
    private const val PAGE_SEND_WAIT_TIME_MS = 4_000L
    private const val SCRIPT_TIMEOUT_MS = 15_000L
    private const val PAGE_LOAD_TIME_MS = 30_000L

    private const val SHOW_PAGE_AFTER_MS = 12_000L

    // It usually needs nothing from the user and is done before that
    private const val SHOW_CHECK_AFTER_MS = 5_000L
    private const val NO_FORM_TIME_MS = 3_000L
    private const val SEND_TIMEOUT_MS = 90_000L
    private const val SEND_BUTTON_WAIT_TIME_MS = 25_000L
    private val IP_BLOCKED_REGEX = Regex("ip range", RegexOption.IGNORE_CASE)
    private const val NEW_THREAD_REDIRECT_TIME_MS = 15_000L
    private const val MAX_BLOCKED_PAGES = 3
    private const val MAX_REJECTED_PAGES = 3
    private const val FILES_DIR_PREFIX = "post_"
    private const val THREAD_IMAGES_HOST = "i.4cdn.org"
    private const val ABOUT_BLANK = "about:blank"
    private const val SITE_REQUESTS_WAIT_TIME_MS = 1_000L
    private const val MAX_SITE_REQUESTS_WAIT_TIME_MS = 10_000L
    private const val POLL_WAIT_TIME_MS = 5_000L
    private const val POPUP_WAIT_TIME_MS = 3_000L
    private const val SEND_AGAIN_ON_PAGE_AFTER_MS = 5_000L
    private const val SEND_AGAIN_AFTER_MS = 10_000L
    private const val NO_FORM_WAIT_TIME_MS = 1_000L

    private val openedPagesCount = AtomicInteger(0)

    val isPageOpened: Boolean
      get() = openedPagesCount.get() > 0
  }
}
