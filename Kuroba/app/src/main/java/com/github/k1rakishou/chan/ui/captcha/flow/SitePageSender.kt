package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Sends a post with the page of the site without showing it. The user has already solved the captcha in the app.
 * */
object SitePageSender {
  private const val TAG = "SitePageSender"
  private const val SEND_TIMEOUT_MS = 45_000L
  private const val ANSWER_TIMEOUT_MS = 180_000L

  sealed interface Result {
    data class Posted(val result: SitePostPage.Result) : Result
    data class Rejected(val message: String) : Result

    /**
     * Something on the page has to be done by the user first (like the check of CloudFlare)
     * */
    data object NotSent : Result

    /**
     * Must not be sent again without the user knowing
     * */
    data object NoAnswer : Result
  }

  @SuppressLint("SetJavaScriptEnabled")
  suspend fun send(page: SitePostPage, userAgent: String): Result = withContext(Dispatchers.Main) {
    requireNotNull(page.captcha) { "Nothing would be sent" }

    val webView = try {
      WebView(AndroidUtils.appContext)
    } catch (error: RuntimeException) {
      // WebView is not installed or is being updated
      Logger.e(TAG, "Failed to create WebView", error)
      return@withContext Result.NotSent
    }

    try {
      webView.settings.apply {
        allowFileAccess = false
        allowContentAccess = false
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        userAgentString = userAgent
        // Nobody sees them
        blockNetworkImage = true
      }
      val metrics = webView.resources.displayMetrics
      webView.measure(
        View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY)
      )
      webView.layout(0, 0, metrics.widthPixels, metrics.heightPixels)

      return@withContext awaitResult(webView, page).also { result -> Logger.d(TAG, "send() ${result::class.simpleName}") }
    } finally {
      webView.stopLoading()
      webView.destroy()
    }
  }

  private suspend fun awaitResult(webView: WebView, page: SitePostPage): Result = coroutineScope {
    val result = CompletableDeferred<Result>()
    var loader: SitePostPageLoader? = null

    fun onFailed() {
      result.complete(if (loader?.wasSubmitted == true) Result.NoAnswer else Result.NotSent)
    }

    val currentLoader = SitePostPageLoader(
      webView = webView,
      page = page,
      confirmFiles = { _, onResult -> onResult(false) },
      nativeForm = object : SitePostPageLoader.NativeForm {
        override fun onSiteError(message: String) {
          result.complete(Result.Rejected(message))
        }

        override fun showPage(message: String?) = onFailed()
        override fun hidePage() = Unit
        override fun showMessage(text: String) = Unit
        override fun showCaptcha(base64Image: String, message: String): Boolean = false
      },
      onMessage = { message -> Logger.d(TAG, "message: $message") },
      onLoading = {},
      onWaiting = {},
      onContentHeight = {},
      onNavigationBlocked = { onFailed() }
    )
    loader = currentLoader

    launch {
      try {
        result.complete(Result.Posted(currentLoader.awaitPosted()))
      } catch (error: IOException) {
        Logger.e(TAG, "awaitPosted() error", error)
        onFailed()
      }
    }
    launch {
      delay(SEND_TIMEOUT_MS)
      if (currentLoader.wasSubmitted) {
        delay(ANSWER_TIMEOUT_MS)
      }
      onFailed()
    }

    result.await().also { coroutineContext.cancelChildren() }
  }
}
