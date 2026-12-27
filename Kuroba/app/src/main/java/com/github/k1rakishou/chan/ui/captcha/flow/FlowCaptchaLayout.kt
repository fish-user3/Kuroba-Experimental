package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.concurrency.KurobaCoroutineScope
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutCallback
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutInterface
import com.github.k1rakishou.chan.ui.captcha.CaptchaHolder
import com.github.k1rakishou.chan.ui.captcha.chan4.Chan4CaptchaLayout
import com.github.k1rakishou.chan.ui.controller.base.Controller
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableButton
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableEditText
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableTextView
import com.github.k1rakishou.chan.ui.theme.widget.TouchBlockingFrameLayout
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.dp
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.AppConstants
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID
import javax.inject.Inject

/**
 * Shows whatever [CaptchaFlow] asks for. The captcha is always solved by the user.
 * */
@SuppressLint("ViewConstructor")
class FlowCaptchaLayout(
  context: Context,
  private val chanDescriptor: ChanDescriptor,
  private val presentControllerFunc: (Controller) -> Unit
) : TouchBlockingFrameLayout(context), AuthenticationLayoutInterface, CaptchaUi {
  @Inject
  lateinit var captchaHolder: CaptchaHolder
  @Inject
  lateinit var appConstants: AppConstants

  private val scope = KurobaCoroutineScope()
  private val container = CaptchaColumn(context)
  private val statusView = ColorizableTextView(context)

  private lateinit var callback: AuthenticationLayoutCallback
  private lateinit var flow: CaptchaFlow
  private var job: Job? = null
  private val captchaViews = mutableListOf<View>()
  private var filesDialog: AlertDialog? = null

  init {
    AppModuleAndroidUtils.extractActivityComponent(getContext())
      .inject(this)
  }

  override fun initialize(
    siteDescriptor: SiteDescriptor,
    authentication: SiteAuthentication,
    callback: AuthenticationLayoutCallback
  ) {
    this.callback = callback
    this.flow = (authentication.customCaptcha as SiteAuthentication.CustomCaptcha.FlowCaptcha).flow

    statusView.gravity = Gravity.CENTER
    statusView.setPadding(dp(16f), dp(16f), dp(16f), dp(16f))

    container.addView(statusView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    addView(container, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
  }

  override fun reset() {
    hardReset()
  }

  override fun hardReset() {
    job?.cancel()
    removeCaptchaViews()

    job = scope.launch {
      try {
        showStatus(getString(R.string.flow_captcha_checking))

        val solution = flow.solve(chanDescriptor, this@FlowCaptchaLayout)
        captchaHolder.addNewSolution(
          siteDescriptor = chanDescriptor.siteDescriptor(),
          solution = solution,
          tokenLifetimeMillis = CaptchaHolder.DEFAULT_TOKEN_LIVE_TIME
        )
        callback.onAuthenticationComplete()
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        Logger.e(TAG, "Failed to solve the captcha", error)
        removeCaptchaViews()
        showError(error.errorMessageOrClassName())
      }
    }
  }

  override fun onDestroy() {
    scope.cancel()
    removeCaptchaViews()
  }

  @SuppressLint("SetJavaScriptEnabled")
  override suspend fun awaitWidgetToken(siteUrl: String, widget: CaptchaWidget): String {
    showStatus(getString(R.string.flow_captcha_solve))

    val tokenDeferred = CompletableDeferred<String>()
    val webView = createWebView(tokenDeferred, WIDGET_HEIGHT_DP)

    webView.settings.javaScriptEnabled = true
    webView.settings.domStorageEnabled = true
    webView.addJavascriptInterface(CaptchaJsInterface(tokenDeferred), CaptchaPages.JS_INTERFACE_NAME)

    val page = CaptchaPages.widget(
      widget = widget,
      isDarkTheme = themeEngine.chanTheme.isDarkTheme,
      nonce = UUID.randomUUID().toString()
    )
    webView.loadDataWithBaseURL(siteUrl, page, "text/html", "utf-8", null)

    return tokenDeferred.await().also { removeCaptchaViews() }
  }

  override suspend fun awaitText(captchaHtml: String): String {
    showStatus(getString(R.string.flow_captcha_enter_text))
    // Let the user get another one if this one is unreadable
    statusView.setOnClickListener { hardReset() }

    val textDeferred = CompletableDeferred<String>()
    val webView = createWebView(textDeferred, TEXT_CAPTCHA_HEIGHT_DP)
    webView.settings.javaScriptEnabled = false
    webView.settings.blockNetworkLoads = true
    webView.loadDataWithBaseURL(null, CaptchaPages.text(captchaHtml), "text/html", "utf-8", null)

    val input = ColorizableEditText(context)
    input.isSingleLine = true
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    input.filters = arrayOf(InputFilter.LengthFilter(MAX_TEXT_LENGTH))

    val button = ColorizableButton(context)
    button.text = getString(R.string.captcha_layout_verify)
    button.setOnClickListener {
      val text = input.text?.toString()?.trim()
      if (!text.isNullOrEmpty()) {
        textDeferred.complete(text)
      }
    }

    listOf(input, button).forEach { view ->
      captchaViews += view
      container.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    return textDeferred.await().also { removeCaptchaViews() }
  }

  override suspend fun awaitImageCaptcha(captcha: ImageCaptcha): ImageCaptcha.Answer? {
    removeCaptchaViews()

    val answerDeferred = CompletableDeferred<ImageCaptcha.Answer?>()
    var tappedAt: Pair<Float, Float>? = null
    lateinit var formView: SitePostFormView

    formView = SitePostFormView(
      context = context,
      accentColor = themeEngine.chanTheme.accentColor,
      listener = object : SitePostFormView.Listener {
        override fun onImageTapped(x: Float, y: Float) {
          tappedAt = x to y
        }

        override fun onNewCaptchaClicked() {
          answerDeferred.complete(null)
        }

        override fun onSendClicked(captchaText: String) {
          val answer = ImageCaptcha.Answer(
            text = captchaText,
            x = tappedAt?.let { (x, _) -> (x * formView.imageWidth).toInt() },
            y = tappedAt?.let { (_, y) -> (y * formView.imageHeight).toInt() }
          )
          answerDeferred.complete(answer)
        }
      }
    )

    if (!formView.showCaptcha(captcha.base64Image, captcha.message)) {
      throw IOException("The site sent a bad captcha image")
    }

    captchaViews += formView
    statusView.visibility = GONE
    container.flexibleView = formView
    container.addView(formView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    // The site also replaces it when it gets old
    val refreshJob = scope.launch {
      delay(IMAGE_CAPTCHA_LIFETIME_MS)
      if (!formView.isTextEntered) {
        answerDeferred.complete(null)
      }
    }

    try {
      return answerDeferred.await()
    } finally {
      refreshJob.cancel()
      removeCaptchaViews()
    }
  }

  override suspend fun awaitPostOnSitePage(page: SitePostPage): SitePostPage.Result {
    val pageMessage = when {
      page.form.sentByOwnButton -> getString(R.string.flow_captcha_own_button)
      page.files.isEmpty() -> getString(R.string.flow_captcha_post_on_site)
      else -> getString(R.string.flow_captcha_post_on_site_with_files, page.files.size)
    }

    removeCaptchaViews()
    // The page has to be visible for its scripts to work, it's covered by the form
    val frame = SitePageFrame(context)
    captchaViews += frame
    // Only the frame gets smaller when there is not enough space (because of the keyboard), never the buttons
    container.flexibleView = frame
    container.addView(frame, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    val webView = createWebView(CompletableDeferred(), SITE_PAGE_HEIGHT_DP, frame)
    val pageHeight = webView.layoutParams.height
    frame.webView = webView
    webView.setBackgroundColor(Color.WHITE)

    val pageButtons = LinearLayout(context)
    val openPageButton = ColorizableButton(context)
    val browserButton = ColorizableButton(context)
    var loader: SitePostPageLoader? = null

    val formView = SitePostFormView(
      context = context,
      accentColor = themeEngine.chanTheme.accentColor,
      listener = object : SitePostFormView.Listener {
        override fun onImageTapped(x: Float, y: Float) {
          loader?.tapImage(x, y)
        }

        override fun onNewCaptchaClicked() {
          loader?.requestNewCaptcha()
        }

        override fun onSendClicked(captchaText: String) {
          loader?.send(captchaText)
        }
      }
    )
    formView.setBackgroundColor(themeEngine.chanTheme.backColor)
    frame.addView(formView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    // The button of the page must not be used before the page is ready
    val loadingView = ColorizableTextView(context)
    loadingView.gravity = Gravity.CENTER
    loadingView.text = getString(R.string.flow_captcha_page_loading)
    loadingView.setBackgroundColor(themeEngine.chanTheme.backColor)
    loadingView.isClickable = true
    loadingView.visibility = if (page.form.sentByOwnButton) VISIBLE else GONE
    frame.addView(loadingView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    var captchaLayout: Chan4CaptchaLayout? = null

    fun switchTo(isPage: Boolean) {
      // It still waits for the captcha while the page is shown
      captchaLayout?.visibility = if (isPage) GONE else VISIBLE
      formView.visibility = if (isPage) GONE else VISIBLE
      openPageButton.visibility = formView.visibility
      if (page.captchaInApp) {
        formView.visibility = GONE
        openPageButton.visibility = GONE
        browserButton.visibility = if (isPage) VISIBLE else GONE
      }
      statusView.visibility = if (isPage) VISIBLE else GONE
      pageButtons.visibility = statusView.visibility
      val height = when {
        !isPage -> formView.minimumHeight
        page.form.sentByOwnButton -> dp(OWN_BUTTON_PAGE_HEIGHT_DP).coerceAtMost(pageHeight)
        else -> pageHeight
      }
      if (frame.webViewHeight != height) {
        frame.webViewHeight = height
        frame.requestLayout()
      }
    }

    val nativeForm = object : SitePostPageLoader.NativeForm {
      override fun showPage(message: String?) {
        if (message != null || statusView.visibility != VISIBLE) {
          showStatus(message ?: pageMessage)
        }
        switchTo(isPage = true)
      }

      override fun hidePage() = switchTo(isPage = false)

      override fun onCaptchaRejected(message: String) {
        showStatus(message)
        statusView.visibility = VISIBLE
        captchaLayout?.hardReset()
      }

      override fun showMessage(text: String) = formView.showMessage(text)

      override fun showCaptcha(base64Image: String, message: String): Boolean = formView.showCaptcha(base64Image, message)
    }

    val currentLoader = SitePostPageLoader(
      webView = webView,
      page = page,
      confirmFiles = ::confirmFiles,
      nativeForm = nativeForm,
      onMessage = ::showStatus,
      onLoading = {
        if (page.form.sentByOwnButton) {
          loadingView.text = getString(R.string.flow_captcha_page_loading)
          loadingView.visibility = VISIBLE
        }
      },
      onContentHeight = { heightDp ->
        loadingView.visibility = GONE
        val height = heightDp
          ?.let { dp(it.toFloat().coerceAtLeast(OWN_BUTTON_PAGE_HEIGHT_DP)).coerceAtMost(pageHeight) }
          ?: pageHeight
        if (frame.webViewHeight != height) {
          frame.webViewHeight = height
          frame.requestLayout()
        }
      },
      onNavigationBlocked = { host -> showStatus(getString(R.string.flow_captcha_navigation_blocked, host)) }
    )
    loader = currentLoader

    openPageButton.text = getString(R.string.flow_captcha_open_page)
    openPageButton.setOnClickListener { currentLoader.usePage(null) }

    val sendButton = ColorizableButton(context)
    sendButton.text = getString(R.string.send)
    sendButton.setOnClickListener { currentLoader.sendFromPage() }

    val wholePageButton = ColorizableButton(context)
    wholePageButton.text = getString(R.string.flow_captcha_whole_page)
    wholePageButton.setOnClickListener { currentLoader.toggleWholePage() }

    // The site doesn't accept the post when anything but its own button is used
    listOfNotNull(wholePageButton, sendButton.takeIf { !page.form.sentByOwnButton }).forEach { view ->
      pageButtons.addView(view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }
    if (page.form.url != null || page.form.sentByOwnButton) {
      browserButton.text = getString(R.string.flow_captcha_open_in_browser)
      browserButton.setOnClickListener {
        AndroidUtils.setClipboardContent("Post", page.fields[page.form.text].orEmpty())
        showStatus(getString(R.string.flow_captcha_text_copied))
        AppModuleAndroidUtils.openLink(page.url.toString())
      }
      captchaViews += browserButton
      container.addView(browserButton, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    val reportButton = ColorizableButton(context)
    reportButton.text = getString(R.string.flow_captcha_copy_report)
    reportButton.setOnClickListener {
      scope.launch {
        AndroidUtils.setClipboardContent("Report", currentLoader.createReport())
        showStatus(getString(R.string.flow_captcha_report_copied))
      }
    }
    pageButtons.addView(reportButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

    listOf(pageButtons, openPageButton).forEach { view ->
      captchaViews += view
      container.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    showStatus(pageMessage)
    if (page.captchaInApp) {
      val layout = Chan4CaptchaLayout(
        context = context,
        chanDescriptor = chanDescriptor,
        presentControllerFunc = presentControllerFunc,
        pageCaptcha = object : Chan4CaptchaLayout.PageCaptcha {
          override suspend fun load(): String = currentLoader.awaitCaptcha()

          override fun send(challenge: String, response: String) {
            statusView.visibility = GONE
            currentLoader.sendCaptcha(mapOf("t-challenge" to challenge, "t-response" to response))
          }
        }
      )
      captchaLayout = layout
      captchaViews += layout
      layout.minimumHeight = formView.minimumHeight
      layout.setBackgroundColor(themeEngine.chanTheme.backColor)
      frame.addView(layout, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      layout.initialize(chanDescriptor.siteDescriptor(), SiteAuthentication.endpointBased()) {}
      layout.reset()
    }
    switchTo(isPage = page.onlyOnPage && !page.captchaInApp)

    return currentLoader.awaitPosted().also { removeCaptchaViews() }
  }

  private fun confirmFiles(names: List<String>, onResult: (Boolean) -> Unit) {
    var confirmed = false

    val dialog = AlertDialog.Builder(context)
      .setTitle(R.string.flow_captcha_confirm_files)
      .setMessage(names.joinToString(separator = "\n"))
      .setPositiveButton(R.string.ok) { _, _ -> confirmed = true }
      .setNegativeButton(R.string.cancel, null)
      .create()
    // Is called no matter how it was closed
    dialog.setOnDismissListener {
      filesDialog = null
      onResult(confirmed)
    }

    filesDialog?.dismiss()
    dialog.show()
    filesDialog = dialog
  }

  private fun createWebView(
    resultDeferred: CompletableDeferred<String>,
    heightDp: Float,
    parent: ViewGroup = container
  ): WebView {
    if (parent === container) {
      removeCaptchaViews()
    }

    val webView = WebView(context)
    captchaViews += webView

    webView.settings.apply {
      allowFileAccess = false
      allowContentAccess = false
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      userAgentString = appConstants.userAgentMightBeOverridden
    }
    webView.setBackgroundColor(Color.TRANSPARENT)
    webView.webViewClient = CaptchaWebViewClient(resultDeferred)

    // The challenge is shown on top of the page, so there must be enough space for it
    val maxHeight = (resources.displayMetrics.heightPixels * MAX_SCREEN_HEIGHT_PART).toInt()
    parent.addView(webView, ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp).coerceAtMost(maxHeight))

    return webView
  }

  private fun removeCaptchaLayout(layout: Chan4CaptchaLayout) {
    captchaViews -= layout
    layout.onDestroy()
    (layout.parent as? ViewGroup)?.removeView(layout)
  }

  private fun removeCaptchaViews() {
    captchaViews.filterIsInstance<Chan4CaptchaLayout>().forEach { layout -> removeCaptchaLayout(layout) }
    filesDialog?.dismiss()
    statusView.visibility = VISIBLE

    captchaViews.forEach { view ->
      (view.parent as? ViewGroup)?.removeView(view)

      if (view is WebView) {
        view.removeJavascriptInterface(CaptchaPages.JS_INTERFACE_NAME)
        view.stopLoading()
        view.destroy()
      }
    }

    captchaViews.clear()
    container.flexibleView = null
  }

  override fun showStatus(text: String) {
    statusView.text = text
    statusView.setOnClickListener(null)
  }

  private fun showError(text: String) {
    statusView.text = getString(R.string.flow_captcha_error, text)
    statusView.setOnClickListener { hardReset() }
  }

  // Is visible to every frame of the page, so it must not be able to do anything besides delivering a string
  private class CaptchaJsInterface(private val tokenDeferred: CompletableDeferred<String>) {
    @JavascriptInterface
    fun onToken(token: String?) {
      if (!token.isNullOrBlank() && token.length <= MAX_TOKEN_LENGTH) {
        tokenDeferred.complete(token)
      } else {
        onError("bad token")
      }
    }

    @JavascriptInterface
    fun onError(error: String?) {
      tokenDeferred.completeExceptionally(IOException("Captcha error: ${error?.take(MAX_ERROR_LENGTH)}"))
    }
  }

  private class CaptchaWebViewClient(private val tokenDeferred: CompletableDeferred<String>) : WebViewClient() {
    // Never leave the captcha page
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
      return request.isForMainFrame
    }

    @Deprecated("Android 6 doesn't call the one above")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
      return true
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
      if (request.url.path?.endsWith("/api.js") == true) {
        tokenDeferred.completeExceptionally(IOException("Failed to load the captcha: ${error.description}"))
      }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
      tokenDeferred.completeExceptionally(IOException("WebView crashed"))
      return true
    }
  }

  /**
   * The bottom of the page must not be cut off when there is less space than it wants
   * */
  private class SitePageFrame(context: Context) : FrameLayout(context) {
    var webView: WebView? = null
    var webViewHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      val maxHeight = when (MeasureSpec.getMode(heightMeasureSpec)) {
        MeasureSpec.UNSPECIFIED -> Int.MAX_VALUE
        else -> MeasureSpec.getSize(heightMeasureSpec)
      }
      webView?.layoutParams?.height = webViewHeight.coerceAtMost(maxHeight)

      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
  }

  companion object {
    private const val TAG = "FlowCaptchaLayout"
    private const val MAX_TOKEN_LENGTH = 4096
    private const val MAX_ERROR_LENGTH = 64
    private const val MAX_TEXT_LENGTH = 32
    private const val IMAGE_CAPTCHA_LIFETIME_MS = 90_000L
    private const val SITE_PAGE_HEIGHT_DP = 1200f
    private const val OWN_BUTTON_PAGE_HEIGHT_DP = 120f
    private const val WIDGET_HEIGHT_DP = 560f
    private const val TEXT_CAPTCHA_HEIGHT_DP = 160f
    private const val MAX_SCREEN_HEIGHT_PART = 0.75f
  }
}
