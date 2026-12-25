package com.github.k1rakishou.chan.features.gigglegrid.oekaki

import kotlin.math.abs
import kotlin.math.max

/**
 * Pixels of a drawing: up to [MAX_FRAMES] frames with [LAYERS_COUNT] layers on top of a white background. Doesn't use
 * anything from Android because the drawings are small and have to be pixel perfect.
 * */
class OekakiDrawing(val width: Int, val height: Int) {
  private val frames = mutableListOf(Frame())
  private val undoHistory = ArrayDeque<Snapshot>()
  private val redoHistory = ArrayDeque<Snapshot>()
  private val visibleLayers = BooleanArray(LAYERS_COUNT) { true }

  var currentFrame: Int = 0
    private set
  var currentLayer: Int = 1

  val framesCount: Int
    get() = frames.size
  val canUndo: Boolean
    get() = undoHistory.isNotEmpty()
  val canRedo: Boolean
    get() = redoHistory.isNotEmpty()
  val isEmpty: Boolean
    get() = frames.size == 1 && frames.first().layers.all { layer -> layer == null || layer.all { pixel -> pixel == 0 } }

  fun isLayerVisible(layer: Int): Boolean = visibleLayers[layer]

  fun toggleLayer(layer: Int) {
    visibleLayers[layer] = !visibleLayers[layer]
  }

  /**
   * Must be called before every change that can be undone.
   * */
  fun beginChange() {
    undoHistory.addLast(createSnapshot())
    if (undoHistory.size > MAX_HISTORY) {
      undoHistory.removeFirst()
    }
    redoHistory.clear()

    val layers = frames[currentFrame].layers
    // The snapshot has the old one
    layers[currentLayer] = layers[currentLayer]?.copyOf() ?: IntArray(width * height)
  }

  fun undo() = restoreSnapshot(from = undoHistory, to = redoHistory)

  fun redo() = restoreSnapshot(from = redoHistory, to = undoHistory)

  fun drawLine(fromX: Int, fromY: Int, toX: Int, toY: Int, brush: Brush) {
    val pixels = frames[currentFrame].layers[currentLayer]
      ?: return

    val distance = max(abs(toX - fromX), abs(toY - fromY))
    for (step in 0..distance) {
      val x = if (distance == 0) fromX else fromX + (toX - fromX) * step / distance
      val y = if (distance == 0) fromY else fromY + (toY - fromY) * step / distance
      drawDot(pixels, x, y, brush)
    }
  }

  private fun drawDot(pixels: IntArray, centerX: Int, centerY: Int, brush: Brush) {
    val size = brush.size.coerceIn(1, MAX_BRUSH_SIZE)
    val startX = centerX - size / 2
    val startY = centerY - size / 2

    for (y in max(0, startY) until (startY + size).coerceAtMost(height)) {
      for (x in max(0, startX) until (startX + size).coerceAtMost(width)) {
        if (brush.round) {
          // Twice as big to not lose the center of brushes with an even size
          val distanceX = 2 * (x - startX) + 1 - size
          val distanceY = 2 * (y - startY) + 1 - size
          if (distanceX * distanceX + distanceY * distanceY > size * size) {
            continue
          }
        }

        if (isInPattern(x, y, brush.tone)) {
          pixels[y * width + x] = brush.color
        }
      }
    }
  }

  /**
   * Fills the area of the same color, all visible layers are taken into account.
   * */
  fun fill(startX: Int, startY: Int, color: Int, tone: Int) {
    if (startX !in 0 until width || startY !in 0 until height) {
      return
    }

    val pixels = frames[currentFrame].layers[currentLayer]
      ?: return
    val picture = compose()
    val oldColor = picture[startY * width + startX]
    val visited = BooleanArray(width * height)
    val queue = IntArray(width * height)
    var queueStart = 0
    var queueEnd = 0

    fun visit(x: Int, y: Int) {
      if (x !in 0 until width || y !in 0 until height) {
        return
      }

      val index = y * width + x
      if (!visited[index] && picture[index] == oldColor) {
        visited[index] = true
        queue[queueEnd++] = index
      }
    }

    visit(startX, startY)

    while (queueStart < queueEnd) {
      val index = queue[queueStart++]
      val x = index % width
      val y = index / width

      if (isInPattern(x, y, tone)) {
        pixels[index] = color
      }

      visit(x - 1, y)
      visit(x + 1, y)
      visit(x, y - 1)
      visit(x, y + 1)
    }
  }

  /**
   * Moves the current layer relative to where it was when the current change began.
   * */
  fun moveLayer(offsetX: Int, offsetY: Int) {
    val original = undoHistory.lastOrNull()?.layers?.get(currentLayer)
      ?: return
    val moved = IntArray(width * height)

    for (y in 0 until height) {
      val oldY = y - offsetY
      if (oldY !in 0 until height) {
        continue
      }

      for (x in 0 until width) {
        val oldX = x - offsetX
        if (oldX in 0 until width) {
          moved[y * width + x] = original[oldY * width + oldX]
        }
      }
    }

    frames[currentFrame].layers[currentLayer] = moved
  }

  fun clear() {
    beginChange()
    frames[currentFrame].layers.fill(null)
  }

  fun selectFrame(index: Int) {
    if (index !in frames.indices || index == currentFrame) {
      return
    }

    currentFrame = index
    clearHistory()
  }

  fun addFrame(copyCurrent: Boolean) {
    if (frames.size >= MAX_FRAMES) {
      return
    }

    val frame = Frame()
    if (copyCurrent) {
      frames[currentFrame].layers.forEachIndexed { index, layer -> frame.layers[index] = layer?.copyOf() }
    }

    frames.add(currentFrame + 1, frame)
    selectFrame(currentFrame + 1)
  }

  fun deleteFrame() {
    if (frames.size <= 1) {
      return
    }

    frames.removeAt(currentFrame)
    currentFrame = currentFrame.coerceAtMost(frames.lastIndex)
    clearHistory()
  }

  /**
   * @return ARGB pixels without transparency
   * */
  fun compose(frameIndex: Int = currentFrame): IntArray {
    val picture = IntArray(width * height) { WHITE }

    frames[frameIndex].layers.forEachIndexed { index, layer ->
      if (layer == null || !visibleLayers[index]) {
        return@forEachIndexed
      }

      for (pixelIndex in picture.indices) {
        if (layer[pixelIndex] != 0) {
          picture[pixelIndex] = layer[pixelIndex]
        }
      }
    }

    return picture
  }

  private fun isInPattern(x: Int, y: Int, tone: Int): Boolean {
    return tone >= HALFTONE_PATTERN[(y and 3) * 4 + (x and 3)]
  }

  private fun createSnapshot() = Snapshot(frames[currentFrame].layers.copyOf())

  private fun restoreSnapshot(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>) {
    val snapshot = from.removeLastOrNull()
      ?: return

    to.addLast(createSnapshot())
    snapshot.layers.copyInto(frames[currentFrame].layers)
  }

  private fun clearHistory() {
    undoHistory.clear()
    redoHistory.clear()
  }

  /**
   * [color] 0 erases, [tone] is how many pixels of the pattern are painted ([SOLID_TONE] is all of them).
   * */
  data class Brush(val color: Int, val size: Int, val round: Boolean, val tone: Int = SOLID_TONE)

  private class Frame {
    val layers = arrayOfNulls<IntArray>(LAYERS_COUNT)
  }

  private class Snapshot(val layers: Array<IntArray?>)

  companion object {
    const val LAYERS_COUNT = 3
    const val MAX_FRAMES = 64
    const val MAX_FPS = 24
    const val MAX_BRUSH_SIZE = 48
    const val SOLID_TONE = 15
    const val WHITE = -1
    private const val MAX_HISTORY = 40

    private val HALFTONE_PATTERN = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
  }
}
