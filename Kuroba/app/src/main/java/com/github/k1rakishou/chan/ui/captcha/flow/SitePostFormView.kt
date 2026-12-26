package com.github.k1rakishou.chan.ui.captcha.flow

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableButton
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableEditText
import com.github.k1rakishou.chan.ui.theme.widget.ColorizableTextView
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.dp
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString

/**
 * The captcha of [SitePostForm.Captcha] with the button that sends the post. Covers the page.
 * */
@SuppressLint("ViewConstructor")
internal class SitePostFormView(
  context: Context,
  accentColor: Int,
  private val listener: Listener
) : LinearLayout(context) {
  private val messageView = ColorizableTextView(context)
  private val imageView = ImageView(context)
  private val input = ColorizableEditText(context)
  private val newCaptchaButton = ColorizableButton(context)
  private val sendButton = ColorizableButton(context)

  private var image: Bitmap? = null
  private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = accentColor
    style = Paint.Style.STROKE
  }

  init {
    orientation = VERTICAL
    // Nothing must get to the page
    isClickable = true
    minimumHeight = dp(MIN_HEIGHT_DP)

    messageView.gravity = Gravity.CENTER
    messageView.setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
    addView(messageView, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    imageView.adjustViewBounds = true
    imageView.scaleType = ImageView.ScaleType.FIT_CENTER
    imageView.maxHeight = (resources.displayMetrics.heightPixels * MAX_IMAGE_HEIGHT_PART).toInt()
    imageView.contentDescription = getString(R.string.flow_captcha_image)
    imageView.setOnTouchListener { _, event ->
      if (event.actionMasked == MotionEvent.ACTION_UP) {
        onImageTapped(event.x, event.y)
      }
      return@setOnTouchListener true
    }
    // Gets smaller when there is not enough space (because of the keyboard), the buttons must always be visible
    addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))

    input.isSingleLine = true
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    input.imeOptions = EditorInfo.IME_ACTION_SEND
    input.filters = arrayOf(InputFilter.LengthFilter(MAX_TEXT_LENGTH))
    input.setOnEditorActionListener { _, actionId, _ ->
      if (actionId == EditorInfo.IME_ACTION_SEND) {
        send()
      }
      return@setOnEditorActionListener actionId == EditorInfo.IME_ACTION_SEND
    }
    addView(input, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    newCaptchaButton.text = getString(R.string.flow_captcha_new)
    newCaptchaButton.setOnClickListener { listener.onNewCaptchaClicked() }
    sendButton.text = getString(R.string.send)
    sendButton.setOnClickListener { send() }

    val buttons = LinearLayout(context)
    listOf(newCaptchaButton, sendButton).forEach { button ->
      buttons.addView(button, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
    }
    addView(buttons, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    showMessage(getString(R.string.flow_captcha_checking))
  }

  fun showMessage(text: String) {
    messageView.text = text
    imageView.setImageDrawable(null)
    image = null
    listOf(imageView, input, newCaptchaButton, sendButton).forEach { view -> view.visibility = GONE }
  }

  /**
   * @return false if it's not an image
   * */
  fun showCaptcha(base64Image: String, message: String): Boolean {
    val bitmap = decodeImage(base64Image)
      ?: return false

    image = bitmap
    imageView.setImageBitmap(bitmap)
    messageView.text = message
    input.setText("")
    listOf(imageView, input, newCaptchaButton, sendButton).forEach { view -> view.visibility = VISIBLE }
    return true
  }

  val isTextEntered: Boolean
    get() = !input.text.isNullOrBlank()

  val imageWidth: Int
    get() = image?.width ?: 0

  val imageHeight: Int
    get() = image?.height ?: 0

  private fun decodeImage(base64Image: String): Bitmap? {
    return try {
      val bytes = Base64.decode(base64Image, Base64.DEFAULT)
      val options = BitmapFactory.Options()
      options.inJustDecodeBounds = true
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)

      // Very big images crash the app when they are drawn
      if (options.outWidth !in 1..SitePostForm.MAX_IMAGE_SIDE || options.outHeight !in 1..SitePostForm.MAX_IMAGE_SIDE) {
        return null
      }

      BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (ignored: IllegalArgumentException) {
      null
    }
  }

  private fun send() {
    val text = input.text?.toString()?.trim().orEmpty()
    if (text.isNotEmpty()) {
      listener.onSendClicked(text)
    }
  }

  private fun onImageTapped(viewX: Float, viewY: Float) {
    val bitmap = image
      ?: return

    val inverted = Matrix()
    if (!imageView.imageMatrix.invert(inverted)) {
      return
    }

    val point = floatArrayOf(viewX - imageView.paddingLeft, viewY - imageView.paddingTop)
    inverted.mapPoints(point)
    val (x, y) = point
    if (x < 0f || y < 0f || x > bitmap.width || y > bitmap.height) {
      return
    }

    val marked = bitmap.copy(Bitmap.Config.ARGB_8888, true)
    markPaint.strokeWidth = bitmap.width / 100f
    Canvas(marked).drawCircle(x, y, bitmap.width / 25f, markPaint)
    imageView.setImageBitmap(marked)

    listener.onImageTapped(x / bitmap.width, y / bitmap.height)
  }

  interface Listener {
    fun onImageTapped(x: Float, y: Float)
    fun onNewCaptchaClicked()
    fun onSendClicked(captchaText: String)
  }

  companion object {
    private const val MAX_TEXT_LENGTH = 32
    private const val MIN_HEIGHT_DP = 320f
    private const val MAX_IMAGE_HEIGHT_PART = 0.4f
  }
}
