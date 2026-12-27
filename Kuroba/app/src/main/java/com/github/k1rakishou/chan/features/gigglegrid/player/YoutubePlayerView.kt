package com.github.k1rakishou.chan.features.gigglegrid.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.github.k1rakishou.chan.features.embed.LinkEmbed
import com.github.k1rakishou.common.resumeValueSafe
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID

/**
 * Can only show videos of YouTube. The page is made by the app, has nothing from the site and can't call the app.
 * */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
class YoutubePlayerView(
  context: Context,
  userAgent: String,
  private val onLinkClicked: (String) -> Unit,
  private val onCrashed: () -> Unit,
  video: LinkEmbed.Youtube? = null
) : WebView(context) {

  init {
    // "height: 100%" is 0 on the page otherwise
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    setBackgroundColor(Color.BLACK)
    settings.apply {
      javaScriptEnabled = true
      // The player uses it
      domStorageEnabled = true
      allowFileAccess = false
      allowContentAccess = false
      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
      setGeolocationEnabled(false)
      setSupportMultipleWindows(false)
      javaScriptCanOpenWindowsAutomatically = false
      // The user has opened the player to watch it
      mediaPlaybackRequiresUserGesture = false
      userAgentString = userAgent
    }

    webViewClient = object : WebViewClient() {
      override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) {
          return false
        }

        if (request.hasGesture() && isYoutubeUrl(request.url.scheme, request.url.host)) {
          onLinkClicked(request.url.toString())
        }

        return true
      }

      override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onCrashed()
        return true
      }
    }
    webChromeClient = object : WebChromeClient() {
      override fun onPermissionRequest(request: PermissionRequest) {
        request.deny()
      }
    }

    // YouTube refuses to play videos without a referrer and wants it to be the id of the app
    val page = YoutubeEmbed.page(nonce = UUID.randomUUID().toString(), video = video)
    loadDataWithBaseURL("https://${context.packageName}/", page, "text/html", "utf-8", null)
  }

  internal suspend fun readState(): YoutubeEmbed.State? {
    val result = suspendCancellableCoroutine { continuation ->
      evaluateJavascript(YoutubeEmbed.SCRIPT_THAT_READS_STATE) { result -> continuation.resumeValueSafe(result) }
    }

    return YoutubeEmbed.State.parse(result)
  }

  fun runScript(script: String) {
    evaluateJavascript(script, null)
  }

  fun release() {
    stopLoading()
    loadUrl("about:blank")
    (parent as? ViewGroup)?.removeView(this)
    destroy()
  }

  companion object {
    internal fun isYoutubeUrl(scheme: String?, host: String?): Boolean {
      return scheme == "https" && (host == "www.youtube.com" || host == "m.youtube.com" || host == "youtu.be")
    }
  }
}
