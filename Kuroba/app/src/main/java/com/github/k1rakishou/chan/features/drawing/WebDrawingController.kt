package com.github.k1rakishou.chan.features.drawing

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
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
import androidx.core.view.doOnLayout
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogButtons
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridFiles
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridListStatus
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.chan.utils.openChooseFileDialogAsync
import com.github.k1rakishou.common.resumeValueSafe
import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

class WebDrawingController(
  context: Context,
  private val tool: WebDrawingTool,
  private val onDrawn: (File) -> Unit
) : GigglegridDialogController(context) {
  private var webView by mutableStateOf<WebView?>(null)
  private var error by mutableStateOf<String?>(null)
  private var isSaving by mutableStateOf(false)

  override val title: String = getString(tool.nameId)
  override val closableByClickingOutside = mutableStateOf(false)
  override val isFullScreen: Boolean = true

  override fun onCreate() {
    super.onCreate()

    launchCatching(onError = { throwable ->
      // Some users may have no WebView installed
      showError(throwable)
      pop()
    }) {
      webView = createWebView()
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    destroyWebView()
  }

  override fun onBack(): Boolean {
    onCloseClicked()
    return true
  }

  override fun onCloseClicked() {
    val currentWebView = webView
    if (currentWebView == null) {
      pop()
      return
    }

    launchCatching {
      if (currentWebView.evaluate(WebDrawing.IS_EMPTY_SCRIPT, CLOSE_TIMEOUT_MS) == "true") {
        pop()
        return@launchCatching
      }

      dialogFactory.createSimpleConfirmationDialog(
        context = context,
        titleTextId = R.string.gigglegrid_oekaki_discard,
        positiveButtonText = getString(R.string.gigglegrid_oekaki_discard_confirm),
        onPositiveButtonClickListener = { pop() }
      )
    }
  }

  private fun attach() {
    val currentWebView = webView
    if (currentWebView == null || isSaving) {
      return
    }

    isSaving = true
    launchCatching(onError = { throwable ->
      isSaving = false
      showError(throwable)
    }) {
      val scriptResult = currentWebView.evaluate(WebDrawing.EXPORT_SCRIPT, EXPORT_TIMEOUT_MS)
      val file = withContext(Dispatchers.IO) {
        val image = WebDrawing.parseExportedImage(scriptResult)
          ?: throw IOException(getString(R.string.drawing_failed_to_save))

        return@withContext GigglegridFiles.newDrawingFile(context, animated = image.isGif)
          .also { file -> file.writeBytes(image.bytes) }
      }

      onDrawn(file)
      pop()
    }
  }

  private suspend fun WebView.evaluate(script: String, timeoutMs: Long): String? {
    // The page doesn't answer when it hangs
    return withTimeoutOrNull(timeoutMs) {
      suspendCancellableCoroutine { continuation ->
        evaluateJavascript(script) { result -> continuation.resumeValueSafe(result) }
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
  private fun createWebView(): WebView {
    val newWebView = WebView(context)
    // "height: 100%" is 0 on the pages otherwise, JS Paint has no place to draw on then
    newWebView.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    newWebView.settings.apply {
      javaScriptEnabled = true
      // JS Paint doesn't work without it, everything is deleted when the window is closed
      domStorageEnabled = true
      allowFileAccess = false
      allowContentAccess = false
      blockNetworkLoads = true
      setGeolocationEnabled(false)
      setSupportMultipleWindows(false)
      setSupportZoom(false)
      useWideViewPort = true
      textZoom = 100
    }
    newWebView.webViewClient = DrawingClient()
    newWebView.webChromeClient = DrawingChromeClient()
    newWebView.setOnTouchListener { view, event ->
      if (event.actionMasked == MotionEvent.ACTION_DOWN) {
        // Drawing must not scroll anything around it
        view.parent?.requestDisallowInterceptTouchEvent(true)
      }
      false
    }

    // The pages choose the size of the canvas and need to know their own one for that
    newWebView.doOnLayout {
      controllerScope.launch {
        // There is only a bit of space left until the keyboard of the reply form is gone
        withTimeoutOrNull(KEYBOARD_TIMEOUT_MS) {
          while (globalWindowInsetsManager.isKeyboardOpened) {
            delay(KEYBOARD_CHECK_INTERVAL_MS)
          }
          delay(KEYBOARD_CHECK_INTERVAL_MS)
        }
        if (webView === newWebView) {
          newWebView.loadUrl(tool.url)
        }
      }
    }
    return newWebView
  }

  private fun destroyWebView() {
    val oldWebView = webView
      ?: return
    webView = null

    oldWebView.stopLoading()
    (oldWebView.parent as? ViewGroup)?.removeView(oldWebView)
    // This may have been called by a callback of the WebView itself
    Handler(Looper.getMainLooper()).post {
      oldWebView.destroy()
      WebStorage.getInstance().deleteOrigin(WebDrawing.ORIGIN)
    }
  }

  private fun chooseFile(callback: ValueCallback<Array<Uri>>) {
    controllerScope.launch {
      var uri: Uri? = null
      try {
        uri = fileChooser.openChooseFileDialogAsync().valueOrNull()
      } finally {
        // The page can't ask for a file again until it gets an answer
        callback.onReceiveValue(uri?.let { chosenUri -> arrayOf(chosenUri) })
      }
    }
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

    GigglegridDialogButtons {
      KurobaComposeTextBarButton(
        enabled = !isSaving,
        text = getString(R.string.gigglegrid_attach),
        onClick = { attach() }
      )
    }
  }

  private inner class DrawingClient : WebViewClient() {

    // Everything is answered here so nothing can get to the internet
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
      val path = WebDrawing.assetPath(tool, request.url.toString())
      val stream = try {
        path?.let { context.assets.open(it) }
      } catch (ignored: IOException) {
        null
      }

      if (path == null || stream == null) {
        Logger.error(TAG) { "No such file: '${request.url}'" }
        return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
      }

      return WebResourceResponse(WebDrawing.mimeType(path), "utf-8", stream)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
      return WebDrawing.assetPath(tool, request.url.toString()) == null
    }

    @Deprecated("Android 6 doesn't call the one above")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
      return WebDrawing.assetPath(tool, url) == null
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
      error = getString(R.string.gigglegrid_site_page_crashed)
      destroyWebView()
      return true
    }
  }

  private inner class DrawingChromeClient : WebChromeClient() {
    override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
      when (consoleMessage.message()) {
        WebDrawing.ATTACH_MESSAGE -> attach()
        WebDrawing.CLOSE_MESSAGE -> pop()
      }

      return true
    }

    override fun onShowFileChooser(
      webView: WebView,
      filePathCallback: ValueCallback<Array<Uri>>,
      fileChooserParams: FileChooserParams
    ): Boolean {
      chooseFile(filePathCallback)
      return true
    }

    // The app asks about it itself
    override fun onJsBeforeUnload(view: WebView, url: String, message: String?, result: JsResult): Boolean {
      result.confirm()
      return true
    }
  }

  companion object {
    private const val TAG = "WebDrawingController"
    private const val KEYBOARD_TIMEOUT_MS = 1_500L
    private const val KEYBOARD_CHECK_INTERVAL_MS = 50L
    private const val CLOSE_TIMEOUT_MS = 2_000L
    private const val EXPORT_TIMEOUT_MS = 30_000L
  }
}
