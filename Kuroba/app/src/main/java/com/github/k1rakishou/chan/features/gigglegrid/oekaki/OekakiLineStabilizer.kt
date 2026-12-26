package com.github.k1rakishou.chan.features.gigglegrid.oekaki

/**
 * The line follows the finger with a delay, so the trembling is not visible. Strength 1 does nothing.
 * */
class OekakiLineStabilizer(private val strength: Int, startX: Float, startY: Float) {
  private var lastX = startX
  private var lastY = startY
  var x: Float = startX
    private set
  var y: Float = startY
    private set

  fun moveTo(newX: Float, newY: Float) {
    lastX = newX
    lastY = newY
    x += (newX - x) / strength.coerceAtLeast(1)
    y += (newY - y) / strength.coerceAtLeast(1)
  }

  /**
   * Brings the line closer to where the finger was lifted, [onMoved] is called for every part.
   * */
  fun finish(onMoved: () -> Unit) {
    if (strength <= 1) {
      return
    }

    repeat(FINISH_STEPS) {
      moveTo(lastX, lastY)
      onMoved()
    }
  }

  companion object {
    const val MAX_STRENGTH = 10
    private const val FINISH_STEPS = 3
  }
}
