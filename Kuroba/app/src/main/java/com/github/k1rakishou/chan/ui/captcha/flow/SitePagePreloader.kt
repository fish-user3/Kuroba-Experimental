package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.core_logger.Logger
import okhttp3.HttpUrl

/**
 * Loads the page of the site while the user is still writing the post, so that there is nothing to wait for when it's
 * sent. Nothing of the post is given to the page here. Must only be used on the main thread.
 * */
object SitePagePreloader {
  private const val TAG = "SitePagePreloader"

  /**
   * Older pages are not used, the site may not accept them anymore
   * */
  const val LIFETIME_MS = 4 * 60 * 1000L

  /**
   * @param cookies see [SitePostPage.cookies]
   * */
  class Request(val url: HttpUrl, val cookies: String?)

  private class LoadedPage(val url: HttpUrl, val webView: WebView, val time: Long)

  private var loadedPage: LoadedPage? = null

  @Volatile
  var isPageLoaded = false
    private set

  @SuppressLint("SetJavaScriptEnabled")
  fun preload(request: Request, userAgent: String) {
    clear()

    try {
      // The page is shown by some activity later
      val webView = WebView(MutableContextWrapper(AndroidUtils.appContext))
      loadedPage = LoadedPage(request.url, webView, SystemClock.elapsedRealtime())
      isPageLoaded = true

      webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        userAgentString = userAgent
      }
      webView.webViewClient = Client(request.url)

      // Has no size on its own because it's not shown anywhere yet
      val metrics = webView.resources.displayMetrics
      webView.measure(
        View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
      )
      webView.layout(0, 0, metrics.widthPixels, metrics.heightPixels)

      SitePostPageLoader.setupCookies(webView, request.url, request.cookies)
      webView.loadUrl(request.url.toString())
    } catch (error: RuntimeException) {
      // WebView is not installed or is being updated
      Logger.e(TAG, "Failed to load the page", error)
      clear()
    }
  }

  /**
   * @return null when there is no page that can be used
   * */
  fun take(url: HttpUrl, context: Context): WebView? {
    val page = loadedPage
      ?: return null
    if (page.url != url || SystemClock.elapsedRealtime() - page.time > LIFETIME_MS) {
      clear()
      return null
    }

    loadedPage = null
    isPageLoaded = false
    (page.webView.context as MutableContextWrapper).baseContext = context
    return page.webView
  }

  fun clear() {
    loadedPage?.webView?.let { webView ->
      webView.stopLoading()
      webView.destroy()
    }
    loadedPage = null
    isPageLoaded = false
  }

  private class Client(private val url: HttpUrl) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
      return request.isForMainFrame && !SitePostPage.isSameOrigin(request.url.toString(), url)
    }

    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
      // The one above is not called for everything
      if (!SitePostPage.isSameOrigin(url, this.url)) {
        discard(view)
      }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
      if (request.isForMainFrame) {
        discard(view)
      }
    }

    // The app is killed when it's not handled
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
      discard(view)
      return true
    }

    // Must not be destroyed inside of the callback
    private fun discard(view: WebView) {
      view.post {
        if (loadedPage?.webView === view) {
          clear()
        }
      }
    }
  }
}
