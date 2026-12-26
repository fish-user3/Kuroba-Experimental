package com.github.k1rakishou.chan.features.view.media.element

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.ScrollView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.image.loader.requestSiteImage
import com.github.k1rakishou.chan.core.site.SiteResolver
import com.github.k1rakishou.chan.core.site.http.limitedBodyString
import com.github.k1rakishou.chan.features.view.media.MediaLocation
import com.github.k1rakishou.chan.features.view.media.ViewableMedia
import com.github.k1rakishou.chan.features.view.media.helper.CloseMediaActionHelper
import com.github.k1rakishou.chan.features.view.media.strip.MediaViewerBottomActionStrip
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableBarButton
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.dp
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.openLink
import com.github.k1rakishou.chan.utils.setVisibilityFast
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.v2.KurobaSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import javax.inject.Inject

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class UnsupportedMediaView(
  context: Context,
  initialMediaViewState: UnsupportedMediaViewState,
  mediaViewContract: MediaViewContract,
  kurobaSettings: KurobaSettings,
  private val onThumbnailFullyLoadedFunc: () -> Unit,
  private val isSystemUiHidden: () -> Boolean,
  override val viewableMedia: ViewableMedia.Unsupported,
  override val pagerPosition: Int,
  override val totalPageItemsCount: Int
) : MediaView<ViewableMedia.Unsupported, UnsupportedMediaView.UnsupportedMediaViewState>(
  context = context,
  attributeSet = null,
  mediaViewContract = mediaViewContract,
  kurobaSettings = kurobaSettings,
  mediaViewState = initialMediaViewState,
) {
  private val mediaViewNotSupportedMessage: TextView
  private val openInBrowserButton: ColorizableBarButton
  private val textScrollView: ScrollView
  private val textView: TextView

  @Inject
  lateinit var siteResolver: SiteResolver

  private val closeMediaActionHelper: CloseMediaActionHelper
  private val gestureDetector: GestureDetector

  override val hasContent: Boolean
    get() = false
  override val mediaViewerActionStrip: MediaViewerBottomActionStrip? = null

  init {
    AppModuleAndroidUtils.extractActivityComponent(context)
      .inject(this)

    inflate(context, R.layout.media_view_unsupported, this)
    setWillNotDraw(false)

    mediaViewNotSupportedMessage = findViewById(R.id.media_not_supported_message)
    openInBrowserButton = findViewById(R.id.open_in_browser_button)
    textScrollView = findViewById(R.id.text_scroll_view)
    textView = findViewById(R.id.text_view)

    val movableContainer = findViewById<ConstraintLayout>(R.id.movable_container)

    if (viewableMedia.mediaLocation is MediaLocation.Remote) {
      mediaViewNotSupportedMessage.text = getString(R.string.media_viewer_media_is_not_supported_downloadable)
    } else {
      mediaViewNotSupportedMessage.text = getString(R.string.media_viewer_media_is_not_supported_not_downloadable)
    }

    closeMediaActionHelper = CloseMediaActionHelper(
      context = context,
      themeEngine = themeEngine,
      requestDisallowInterceptTouchEvent = { this.parent.requestDisallowInterceptTouchEvent(true) },
      onAlphaAnimationProgress = { alpha -> mediaViewContract.changeMediaViewerBackgroundAlpha(alpha) },
      movableContainerFunc = { movableContainer },
      invalidateFunc = { invalidate() },
      closeMediaViewer = { mediaViewContract.closeMediaViewer() },
      topPaddingFunc = { toolbarHeight() },
      bottomPaddingFunc = { globalWindowInsetsManager.bottom() },
      topGestureInfo = createGestureAction(isTopGesture = true),
      bottomGestureInfo = createGestureAction(isTopGesture = false)
    )

    val mediaLocation = viewableMedia.mediaLocation

    if (mediaLocation is MediaLocation.Remote) {
      openInBrowserButton.setVisibilityFast(VISIBLE)

      openInBrowserButton.setOnClickListener {
        openLink(mediaLocation.urlRaw)
      }
    } else {
      openInBrowserButton.setVisibilityFast(GONE)
    }

    gestureDetector = GestureDetector(context, GestureDetectorListener(mediaViewContract))

    movableContainer.setOnTouchListener { v, event ->
      if (visibility != VISIBLE) {
        return@setOnTouchListener false
      }

      gestureDetector.onTouchEvent(event)
      return@setOnTouchListener true
    }
  }

  override fun preload() {
    // do not preload unsupported media
  }

  override fun bind() {
    onThumbnailFullyLoadedFunc()
  }

  override fun show(isLifecycleChange: Boolean) {
    super.updateComponentsWithViewableMedia(pagerPosition, totalPageItemsCount, viewableMedia)

    onSystemUiVisibilityChanged(isSystemUiHidden())
    loadText()
  }

  override fun hide(isLifecycleChange: Boolean, isPausing: Boolean, isBecomingInactive: Boolean) {
    // no-op
  }

  override fun unbind() {
    closeMediaActionHelper.onDestroy()
  }

  override fun onInsetsChanged() {
    updateTextPaddings()
  }

  private fun updateTextPaddings() {
    val padding = dp(16f)
    textScrollView.setPadding(padding, toolbarHeight() + padding, padding, globalWindowInsetsManager.bottom() + padding)
  }

  private fun loadText() {
    val url = (viewableMedia.mediaLocation as? MediaLocation.Remote)?.urlRaw?.toHttpUrlOrNull()
      ?: return
    if (!url.encodedPath.endsWith(".txt", ignoreCase = true) || textView.text.isNotEmpty()) {
      return
    }

    scope.launch {
      try {
        val text = withContext(Dispatchers.IO) { downloadText(url) }
        textView.text = text
        updateTextPaddings()
        textScrollView.setVisibilityFast(VISIBLE)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        Logger.e(TAG, "Failed to load $url", error)
        mediaViewNotSupportedMessage.text = error.errorMessageOrClassName()
      }
    }
  }

  private suspend fun downloadText(url: HttpUrl): String {
    val site = siteResolver.findSiteForUrl(url.toString())
      ?: throw IOException("Unknown site")

    return site.dependencies.proxiedOkHttpClient.okHttpClient().requestSiteImage(site, url).use { response ->
      if (!response.isSuccessful) {
        throw IOException("Bad response from the site (${response.code})")
      }

      return@use textToShow(response.limitedBodyString(MAX_TEXT_SIZE), getString(R.string.media_viewer_text_is_cut))
    }
  }

  override fun onInterceptTouchEvent(ev: MotionEvent?): Boolean {
    val canScrollText = textScrollView.visibility == VISIBLE
      && (textScrollView.canScrollVertically(1) || textScrollView.canScrollVertically(-1))
    if (canScrollText) {
      // Otherwise scrolling would close the viewer
      return super.onInterceptTouchEvent(ev)
    }

    if (ev != null && closeMediaActionHelper.onInterceptTouchEvent(ev)) {
      return true
    }

    return super.onInterceptTouchEvent(ev)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (closeMediaActionHelper.onTouchEvent(event)) {
      return true
    }

    return super.onTouchEvent(event)
  }

  override fun draw(canvas: Canvas) {
    super.draw(canvas)
    closeMediaActionHelper.onDraw(canvas)
  }

  class UnsupportedMediaViewState : MediaViewState() {
    override fun clone(): MediaViewState {
      return this
    }

    override fun updateFrom(other: MediaViewState?) {
    }
  }

  class GestureDetectorListener(
    private val mediaViewContract: MediaViewContract,
  ) : GestureDetector.SimpleOnGestureListener() {

    override fun onDown(e: MotionEvent): Boolean {
      return true
    }

    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
      mediaViewContract.onTapped()
      return false
    }
  }

  companion object {
    private const val TAG = "UnsupportedMediaView"
    private const val MAX_TEXT_SIZE = 512L * 1024
    private const val MAX_SHOWN_LENGTH = 50_000
    private const val MAX_SHOWN_LINES = 2_000
    private const val MAX_LINE_LENGTH = 1_000

    /**
     * Huge texts and endless lines would freeze the app
     * */
    internal fun textToShow(text: String, cutMessage: String): String {
      val lines = text.take(MAX_SHOWN_LENGTH).lineSequence()
        .flatMap { line -> if (line.length <= MAX_LINE_LENGTH) sequenceOf(line) else line.chunkedSequence(MAX_LINE_LENGTH) }
        .take(MAX_SHOWN_LINES + 1)
        .toList()
      val isCut = text.length > MAX_SHOWN_LENGTH || lines.size > MAX_SHOWN_LINES
      val shownText = lines.take(MAX_SHOWN_LINES).joinToString(separator = "\n")

      return if (isCut) "$shownText\n\n$cutMessage" else shownText.ifEmpty { " " }
    }
  }
}