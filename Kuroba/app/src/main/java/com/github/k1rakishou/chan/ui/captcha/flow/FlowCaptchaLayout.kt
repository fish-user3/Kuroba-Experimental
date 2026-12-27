package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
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
import androidx.annotation.StringRes
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.concurrency.KurobaCoroutineScope
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutCallback
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutInterface
import com.github.k1rakishou.chan.ui.captcha.CaptchaHolder
import com.github.k1rakishou.chan.ui.captcha.chan4.Chan4CaptchaLayout
import com.github.k1rakishou.chan.ui.controller.base.Controller
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableButton
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableProgressBar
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
import com.github.k1rakishou.v2.KurobaSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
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
  @Inject
  lateinit var kurobaSettings: KurobaSettings

  private val scope = KurobaCoroutineScope()
  private val container = CaptchaColumn(context)
  private val statusView = ColorizableTextView(context)

  private lateinit var callback: AuthenticationLayoutCallback
  private lateinit var flow: CaptchaFlow
  private var job: Job? = null
  private val captchaViews = mutableListOf<View>()
  private var filesDialog: AlertDialog? = null

  private val maxWebViewHeight: Int
    get() = (resources.displayMetrics.heightPixels * MAX_SCREEN_HEIGHT_PART).toInt()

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

  override suspend fun awaitPostOnSitePage(page: SitePostPage): SitePostPage.Result {
    removeCaptchaViews()
    // The page has to be visible for its scripts to work, it's covered by the captcha
    val frame = SitePageFrame(context)
    captchaViews += frame
    // Only the frame gets smaller when there is not enough space (because of the keyboard), never the buttons
    container.flexibleView = frame
    container.addView(frame, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    val webView = createWebView(CompletableDeferred(), SITE_PAGE_HEIGHT_DP, frame)
    webView.setBackgroundColor(Color.WHITE)
    frame.webView = webView

    val window = SitePageWindow(page, frame, kurobaSettings.application.showPostingDetails.read())
    val loader = SitePostPageLoader(webView, page, window)
    window.addButtons(loader)

    if (page.captchaInApp) {
      window.addCaptcha(loader)
      window.showCaptcha()
    } else {
      window.addLoadingView()
      window.showPage(window.pageMessage)
    }

    return loader.awaitPosted().also { removeCaptchaViews() }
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
    parent.addView(webView, ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp).coerceAtMost(maxWebViewHeight))

    return webView
  }

  private fun removeCaptchaViews() {
    filesDialog?.dismiss()
    statusView.visibility = VISIBLE

    captchaViews.forEach { view ->
      if (view is Chan4CaptchaLayout) {
        view.onDestroy()
      }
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
   * The page of the site with the buttons below it. There is only a loading view while the user has nothing to do.
   * */
  private inner class SitePageWindow(
    private val page: SitePostPage,
    private val frame: SitePageFrame,
    private val alwaysShowDetails: Boolean
  ) : SitePostPageLoader.Window {
    val pageMessage = when {
      !page.captchaInApp -> getString(R.string.flow_captcha_own_button)
      page.files.isEmpty() -> getString(R.string.flow_captcha_post_on_site)
      else -> getString(R.string.flow_captcha_post_on_site_with_files, page.files.size)
    }
    private val maxPageHeight = dp(SITE_PAGE_HEIGHT_DP).coerceAtMost(maxWebViewHeight)
    private val browserButton = ColorizableButton(context)
    private val pageButtons = LinearLayout(context)
    private var loadingView: View? = null
    private var captchaLayout: Chan4CaptchaLayout? = null
    private var isPageShown = false
    private var areDetailsShown = alwaysShowDetails
    private val detailButtons = mutableListOf<View>(browserButton)
    private lateinit var moreButton: View

    fun addButtons(loader: SitePostPageLoader) {
      browserButton.text = getString(R.string.flow_captcha_open_in_browser)
      browserButton.setOnClickListener {
        AndroidUtils.setClipboardContent("Post", page.fields[page.form.text].orEmpty())
        showStatus(getString(R.string.flow_captcha_text_copied))
        AppModuleAndroidUtils.openLink(page.url.toString())
      }

      moreButton = addPageButton(R.string.flow_captcha_more) {
        areDetailsShown = true
        updateVisibility()
      }
      detailButtons += addPageButton(R.string.flow_captcha_whole_page) { loader.toggleWholePage() }
      addPageButton(R.string.send) { loader.sendFromPage() }
      detailButtons += addPageButton(R.string.flow_captcha_copy_report) {
        scope.launch {
          AndroidUtils.setClipboardContent("Report", loader.createReport())
          showStatus(getString(R.string.flow_captcha_report_copied))
        }
      }

      listOf(browserButton, pageButtons).forEach { view ->
        captchaViews += view
        container.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      }
    }

    private fun addPageButton(@StringRes textId: Int, onClick: () -> Unit): View {
      val button = ColorizableButton(context)
      button.text = getString(textId)
      button.setOnClickListener { onClick() }
      pageButtons.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
      return button
    }

    /**
     * The button of the page must not be used before the page is ready
     * */
    fun addLoadingView() {
      val textView = ColorizableTextView(context)
      textView.gravity = Gravity.CENTER
      textView.setPadding(0, dp(8f), 0, 0)
      textView.text = getString(R.string.flow_captcha_posting)

      val view = LinearLayout(context)
      view.orientation = LinearLayout.VERTICAL
      view.gravity = Gravity.CENTER
      view.addView(ColorizableProgressBar(context), dp(PROGRESS_SIZE_DP), dp(PROGRESS_SIZE_DP))
      view.addView(textView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      view.setBackgroundColor(themeEngine.chanTheme.backColor)
      view.isClickable = true
      frame.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
      loadingView = view
    }

    fun addCaptcha(loader: SitePostPageLoader) {
      val layout = Chan4CaptchaLayout(
        context = context,
        chanDescriptor = chanDescriptor,
        presentControllerFunc = presentControllerFunc,
        pageCaptcha = object : Chan4CaptchaLayout.PageCaptcha {
          override suspend fun load(): String = loader.awaitCaptcha()

          override fun send(challenge: String, response: String) {
            statusView.visibility = GONE
            loader.sendCaptcha(mapOf("t-challenge" to challenge, "t-response" to response))
          }
        }
      )
      captchaLayout = layout
      captchaViews += layout
      layout.minimumHeight = dp(MIN_CAPTCHA_HEIGHT_DP)
      layout.setBackgroundColor(themeEngine.chanTheme.backColor)
      frame.addView(layout, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      layout.initialize(chanDescriptor.siteDescriptor(), SiteAuthentication.endpointBased()) {}
      layout.reset()
    }

    override fun onPageLoading() {
      loadingView?.visibility = VISIBLE
      updateVisibility()
    }

    override fun showPage(message: String?) {
      if (message != null || !isPageShown) {
        showStatus(message ?: pageMessage)
      }
      switchTo(isPage = true)
    }

    override fun showCaptcha() = switchTo(isPage = false)

    private fun switchTo(isPage: Boolean) {
      isPageShown = isPage
      updateVisibility()
      // It still waits for the captcha while the page is shown
      captchaLayout?.visibility = if (isPage) GONE else VISIBLE
      frame.webViewHeight = when {
        !isPage -> dp(MIN_CAPTCHA_HEIGHT_DP)
        loadingView != null -> dp(MIN_PAGE_HEIGHT_DP).coerceAtMost(maxPageHeight)
        else -> maxPageHeight
      }
    }

    private fun updateVisibility() {
      val isLoading = loadingView?.visibility == VISIBLE
      val isPageUsed = isPageShown && (!isLoading || alwaysShowDetails)

      listOf(statusView, pageButtons).forEach { view -> view.visibility = if (isPageUsed) VISIBLE else GONE }
      detailButtons.forEach { view -> view.visibility = if (isPageUsed && areDetailsShown) VISIBLE else GONE }
      moreButton.visibility = if (areDetailsShown) GONE else VISIBLE
    }

    override fun onCaptchaRejected(message: String) {
      showCaptcha()
      showStatus(message)
      statusView.visibility = VISIBLE
      captchaLayout?.hardReset()
    }

    override fun showMessage(text: String) = showStatus(text)

    override fun setPageHeight(heightDp: Int?) {
      if (loadingView?.visibility == VISIBLE) {
        loadingView?.visibility = GONE
        updateVisibility()
      }
      frame.webViewHeight = heightDp
        ?.let { height -> dp(height.toFloat().coerceAtLeast(MIN_PAGE_HEIGHT_DP)).coerceAtMost(maxPageHeight) }
        ?: maxPageHeight
    }

    override fun confirmFiles(names: List<String>, onResult: (Boolean) -> Unit) {
      this@FlowCaptchaLayout.confirmFiles(names, onResult)
    }
  }

  /**
   * The bottom of the page must not be cut off when there is less space than it wants
   * */
  private class SitePageFrame(context: Context) : FrameLayout(context) {
    var webView: WebView? = null
    var webViewHeight = 0
      set(value) {
        if (field != value) {
          field = value
          requestLayout()
        }
      }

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
    private const val SITE_PAGE_HEIGHT_DP = 1200f
    private const val MIN_PAGE_HEIGHT_DP = 120f
    private const val PROGRESS_SIZE_DP = 40f
    private const val MIN_CAPTCHA_HEIGHT_DP = 320f
    private const val WIDGET_HEIGHT_DP = 560f
    private const val MAX_SCREEN_HEIGHT_PART = 0.75f
  }
}
