package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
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
import android.widget.LinearLayout
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.concurrency.KurobaCoroutineScope
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutCallback
import com.github.k1rakishou.chan.ui.captcha.AuthenticationLayoutInterface
import com.github.k1rakishou.chan.ui.captcha.CaptchaHolder
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableButton
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableEditText
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableTextView
import com.github.k1rakishou.chan.ui.theme.widget.TouchBlockingFrameLayout
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.dp
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.AppConstants
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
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
  private val chanDescriptor: ChanDescriptor
) : TouchBlockingFrameLayout(context), AuthenticationLayoutInterface, CaptchaUi {
  @Inject
  lateinit var captchaHolder: CaptchaHolder
  @Inject
  lateinit var appConstants: AppConstants

  private val scope = KurobaCoroutineScope()
  private val container = LinearLayout(context)
  private val statusView = ColorizableTextView(context)

  private lateinit var callback: AuthenticationLayoutCallback
  private lateinit var flow: CaptchaFlow
  private var job: Job? = null
  private val captchaViews = mutableListOf<View>()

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

    container.orientation = LinearLayout.VERTICAL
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

  private fun createWebView(resultDeferred: CompletableDeferred<String>, heightDp: Float): WebView {
    removeCaptchaViews()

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
    container.addView(webView, ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp).coerceAtMost(maxHeight))

    return webView
  }

  private fun removeCaptchaViews() {
    captchaViews.forEach { view ->
      container.removeView(view)

      if (view is WebView) {
        view.removeJavascriptInterface(CaptchaPages.JS_INTERFACE_NAME)
        view.stopLoading()
        view.destroy()
      }
    }

    captchaViews.clear()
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

  companion object {
    private const val TAG = "FlowCaptchaLayout"
    private const val MAX_TOKEN_LENGTH = 4096
    private const val MAX_ERROR_LENGTH = 64
    private const val MAX_TEXT_LENGTH = 32
    private const val WIDGET_HEIGHT_DP = 560f
    private const val TEXT_CAPTCHA_HEIGHT_DP = 160f
    private const val MAX_SCREEN_HEIGHT_PART = 0.75f
  }
}
