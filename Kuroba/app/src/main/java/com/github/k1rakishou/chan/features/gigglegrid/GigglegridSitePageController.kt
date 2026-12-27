package com.github.k1rakishou.chan.features.gigglegrid

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityListener
import com.github.k1rakishou.chan.ui.captcha.flow.SitePageReport
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.common.CookieBuilder
import com.google.gson.JsonParser
import kotlinx.coroutines.Job
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Shows a page of the site for the things that can't be done natively (or when the native version doesn't work). The page
 * can't leave the site, can't call anything in the app and gets the microphone only after the user has agreed to it.
 * */
class GigglegridSitePageController(
  context: Context,
  private val pageUrl: HttpUrl,
  private val cookies: String,
  private val hasReport: Boolean = false
) : GigglegridDialogController(context) {
  private var webView by mutableStateOf<WebView?>(null)
  private var error by mutableStateOf<String?>(null)
  private var microphoneJob: Job? = null
  private var microphoneRequest: PermissionRequest? = null
  private var microphoneAllowed = false

  override val title: String = pageUrl.host
  override val closableByClickingOutside = mutableStateOf(false)

  // Nobody should be listening when the user can't see the page
  private val visibilityListener = ApplicationVisibilityListener { visibility ->
    if (visibility.isInBackground() && webView != null) {
      error = getString(R.string.gigglegrid_site_page_closed_in_background)
      destroyWebView()
    }
  }

  override fun onCreate() {
    super.onCreate()
    applicationVisibilityManager.addListener(visibilityListener)

    launchCatching(onError = { throwable ->
      // Some users may have no WebView installed
      showError(throwable)
      pop()
    }) {
      if (confirmProxyBypass(pageUrl)) {
        webView = createWebView()
      } else {
        pop()
      }
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    applicationVisibilityManager.removeListener(visibilityListener)
    destroyWebView()
  }

  override fun onBack(): Boolean {
    val currentWebView = webView
    if (currentWebView != null && currentWebView.canGoBack()) {
      currentWebView.goBack()
      return true
    }

    return super.onBack()
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun createWebView(): WebView {
    val newWebView = WebView(context)
    // "height: 100%" is 0 on the page otherwise
    newWebView.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    newWebView.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      allowFileAccess = false
      allowContentAccess = false
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      setGeolocationEnabled(false)
      setSupportMultipleWindows(false)
      javaScriptCanOpenWindowsAutomatically = false
      userAgentString = appConstants.userAgentMightBeOverridden
    }
    newWebView.webViewClient = SitePageClient()
    newWebView.webChromeClient = SitePageChromeClient()

    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    // The captcha is shown in an iframe
    cookieManager.setAcceptThirdPartyCookies(newWebView, true)
    CookieBuilder(cookies).cookieParts().forEach { cookie ->
      cookieManager.setCookie(pageUrl.toString(), "${cookie.key}=${cookie.value}; Path=/; Secure; HttpOnly")
    }

    newWebView.loadUrl(pageUrl.toString())
    return newWebView
  }

  private fun destroyWebView() {
    microphoneJob?.cancel()
    microphoneRequest?.deny()
    microphoneRequest = null
    microphoneAllowed = false

    webView?.let { oldWebView ->
      // Leaves the voice chat and releases the microphone
      oldWebView.stopLoading()
      oldWebView.loadUrl("about:blank")
      (oldWebView.parent as? android.view.ViewGroup)?.removeView(oldWebView)
      oldWebView.destroy()
    }
    webView = null
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val currentWebView = webView
    if (currentWebView == null) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = error == null,
        onRetry = {
          error = null
          webView = createWebView()
        }
      )
      return
    }

    AndroidView(
      modifier = Modifier.fillMaxWidth().weight(1f),
      factory = { currentWebView }
    )

    if (hasReport) {
      GigglegridDialogButtons {
        KurobaComposeTextBarButton(
          text = getString(R.string.flow_captcha_copy_report),
          onClick = { copyReport(currentWebView) }
        )
      }
    }
  }

  // Only the page itself, no cookies
  private fun copyReport(currentWebView: WebView) {
    if (!isSiteUrl(currentWebView.url, pageUrl)) {
      return
    }

    currentWebView.evaluateJavascript("document.documentElement.outerHTML.slice(0, $MAX_REPORT_LENGTH)") { json ->
      val html = runCatching { JsonParser.parseString(json).asString }.getOrNull().orEmpty()
      AndroidUtils.setClipboardContent("Report", SitePageReport.cleanHtml(html))
      showToast(getString(R.string.flow_captcha_report_copied))
    }
  }

  private fun requestMicrophone(request: PermissionRequest) {
    microphoneJob?.cancel()
    microphoneRequest?.deny()
    microphoneRequest = request

    microphoneJob = launchCatching(onError = { throwable ->
      denyMicrophone(request)
      showError(throwable)
    }) {
      val allowed = microphoneAllowed || confirm(
        title = getString(R.string.gigglegrid_microphone_request_title, pageUrl.host),
        description = getString(R.string.gigglegrid_microphone_request_description),
        button = R.string.gigglegrid_allow
      )

      // The page could have been changed while the user was thinking
      if (allowed && requestMicrophonePermission() && isSiteUrl(webView?.url, pageUrl) && microphoneRequest === request) {
        microphoneAllowed = true
        microphoneRequest = null
        request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
      } else {
        denyMicrophone(request)
      }
    }
  }

  private fun denyMicrophone(request: PermissionRequest) {
    if (microphoneRequest === request) {
      microphoneRequest = null
      request.deny()
    }
  }

  private inner class SitePageClient : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
      return request.isForMainFrame && shouldBlock(request.url.toString())
    }

    // shouldOverrideUrlLoading() is not called for POST requests and everything on Android 6
    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
      microphoneAllowed = false

      if (url != "about:blank" && shouldBlock(url)) {
        view.stopLoading()
        // Must not be called from inside of the callback
        view.post { if (webView === view) view.loadUrl(pageUrl.toString()) }
      }
    }

    // Threads are opened by the scripts of the site without loading a new page
    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
      microphoneAllowed = false
    }

    private fun shouldBlock(url: String): Boolean {
      if (isSiteUrl(url, pageUrl)) {
        return false
      }

      showErrorToast(getString(R.string.flow_captcha_navigation_blocked, Uri.parse(url).host ?: url.take(32)))
      return true
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
      error = getString(R.string.gigglegrid_site_page_crashed)
      destroyWebView()
      return true
    }
  }

  private inner class SitePageChromeClient : WebChromeClient() {
    override fun onPermissionRequest(request: PermissionRequest) {
      if (isMicrophoneRequestAllowed(request.origin?.toString(), request.resources, pageUrl)) {
        requestMicrophone(request)
      } else {
        request.deny()
      }
    }

    override fun onPermissionRequestCanceled(request: PermissionRequest) {
      if (microphoneRequest === request) {
        microphoneRequest = null
        microphoneJob?.cancel()
      }
    }

    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
      callback.invoke(origin, false, false)
    }

    // Files are attached in the reply form of the app
    override fun onShowFileChooser(
      webView: WebView,
      filePathCallback: ValueCallback<Array<Uri>>,
      fileChooserParams: FileChooserParams
    ): Boolean {
      filePathCallback.onReceiveValue(null)
      return true
    }

    // The page must not be able to show dialogs on top of the app
    override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      result.cancel()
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
    private const val MAX_REPORT_LENGTH = 40_000

    internal fun isSiteUrl(url: String?, siteUrl: HttpUrl): Boolean {
      val httpUrl = url?.toHttpUrlOrNull()
        ?: return false

      return httpUrl.scheme == siteUrl.scheme && httpUrl.host == siteUrl.host && httpUrl.port == siteUrl.port
    }

    internal fun isMicrophoneRequestAllowed(origin: String?, resources: Array<String>?, siteUrl: HttpUrl): Boolean {
      return isSiteUrl(origin, siteUrl) && resources?.toList() == listOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
    }
  }
}
