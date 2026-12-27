package com.github.k1rakishou.chan.features.embed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

internal class EmbedPreviewDrawable(
  private val bitmap: Bitmap?,
  private val isPlayable: Boolean,
  maxWidth: Int,
  maxHeight: Int
) : Drawable() {
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

  init {
    val ratio = if (bitmap == null) VIDEO_RATIO else bitmap.width / bitmap.height.coerceAtLeast(1).toFloat()
    val width = minOf(maxWidth.toFloat(), maxHeight * ratio)
    setBounds(0, 0, width.toInt().coerceAtLeast(1), (width / ratio).toInt().coerceAtLeast(1))
  }

  override fun draw(canvas: Canvas) {
    if (bitmap != null) {
      canvas.drawBitmap(bitmap, null, bounds, paint)
    } else {
      paint.color = Color.BLACK
      canvas.drawRect(bounds, paint)
    }

    if (isPlayable) {
      drawPlayButton(canvas)
    }
  }

  private fun drawPlayButton(canvas: Canvas) {
    val x = bounds.exactCenterX()
    val y = bounds.exactCenterY()
    val radius = minOf(bounds.width(), bounds.height()) * 0.2f

    paint.color = PLAY_BUTTON_COLOR
    canvas.drawCircle(x, y, radius, paint)

    val triangle = Path().apply {
      moveTo(x - radius * 0.35f, y - radius * 0.5f)
      lineTo(x + radius * 0.55f, y)
      lineTo(x - radius * 0.35f, y + radius * 0.5f)
      close()
    }
    paint.color = Color.WHITE
    canvas.drawPath(triangle, paint)
  }

  override fun setAlpha(alpha: Int) = Unit

  override fun setColorFilter(colorFilter: ColorFilter?) = Unit

  @Deprecated("Deprecated in Java")
  override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

  companion object {
    private const val VIDEO_RATIO = 16f / 9f
    private val PLAY_BUTTON_COLOR = Color.argb(180, 0, 0, 0)
  }
}
