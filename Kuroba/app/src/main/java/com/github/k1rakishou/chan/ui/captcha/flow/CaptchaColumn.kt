package com.github.k1rakishou.chan.ui.captcha.flow

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * A column where only [flexibleView] gets smaller when there is not enough space.
 *
 * It's not a LinearLayout with weights because that one measures the view twice, first with all of the space. The
 * captcha of 4chan then can't be scrolled to its end.
 * */
internal class CaptchaColumn(context: Context) : ViewGroup(context) {
  var flexibleView: View? = null

  private val visibleChildren: List<View>
    get() = (0 until childCount).map { index -> getChildAt(index) }.filter { child -> child.visibility != GONE }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    var usedHeight = 0

    // The flexible one goes last
    visibleChildren.sortedBy { child -> child === flexibleView }.forEach { child ->
      measureChild(child, widthMeasureSpec, restOf(heightMeasureSpec, usedHeight))
      usedHeight += child.measuredHeight
    }

    setMeasuredDimension(
      getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
      resolveSize(usedHeight, heightMeasureSpec)
    )
  }

  private fun restOf(heightMeasureSpec: Int, usedHeight: Int): Int {
    if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
      return heightMeasureSpec
    }

    val height = (MeasureSpec.getSize(heightMeasureSpec) - usedHeight).coerceAtLeast(0)
    return MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST)
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    var childTop = 0

    visibleChildren.forEach { child ->
      child.layout(0, childTop, child.measuredWidth, childTop + child.measuredHeight)
      childTop += child.measuredHeight
    }
  }
}
