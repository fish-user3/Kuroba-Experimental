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

  // Moving the slider is one change
  private var lastOpacityLayer: Int? = null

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
    get() = frames.size == 1 && frames.first().layers.all { layer -> layer.isEmpty }

  /**
   * An image is not enough to show the lines moving
   * */
  val isAnimated: Boolean
    get() = frames.size > 1 || frames.first().hasLineBoil

  fun isLayerVisible(layer: Int): Boolean = frames[currentFrame].layers[layer].visible

  fun layerOpacity(layer: Int): Int = frames[currentFrame].layers[layer].opacity

  fun hasLineBoil(layer: Int): Boolean = frames[currentFrame].layers[layer].lineBoil

  fun hasLineBoilInFrame(frame: Int): Boolean = frames[frame].hasLineBoil

  fun toggleLayer(layer: Int) = changeLayer(layer) { copy(visible = !visible) }

  fun toggleLineBoil(layer: Int) = changeLayer(layer) { copy(lineBoil = !lineBoil) }

  fun setLayerOpacity(layer: Int, opacity: Int) {
    if (lastOpacityLayer != layer) {
      saveSnapshot()
      lastOpacityLayer = layer
    }

    val layers = frames[currentFrame].layers
    layers[layer] = layers[layer].copy(opacity = opacity.coerceIn(0, MAX_OPACITY))
  }

  private fun changeLayer(layer: Int, change: Layer.() -> Layer) {
    saveSnapshot()
    val layers = frames[currentFrame].layers
    layers[layer] = layers[layer].change()
  }

  /**
   * Must be called before every change of the pixels that can be undone.
   * */
  fun beginChange() {
    // The snapshot has the old one
    changeLayer(currentLayer) { copy(pixels = pixels?.copyOf() ?: IntArray(width * height)) }
  }

  private fun saveSnapshot() {
    undoHistory.addLast(createSnapshot())
    if (undoHistory.size > MAX_HISTORY) {
      undoHistory.removeFirst()
    }
    redoHistory.clear()
    lastOpacityLayer = null
  }

  fun undo() = restoreSnapshot(from = undoHistory, to = redoHistory)

  fun redo() = restoreSnapshot(from = redoHistory, to = undoHistory)

  fun drawLine(fromX: Int, fromY: Int, toX: Int, toY: Int, brush: Brush) {
    val pixels = frames[currentFrame].layers[currentLayer].pixels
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

    val pixels = frames[currentFrame].layers[currentLayer].pixels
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
    val original = undoHistory.lastOrNull()?.layers?.get(currentLayer)?.pixels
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

    val layers = frames[currentFrame].layers
    layers[currentLayer] = layers[currentLayer].copy(pixels = moved)
  }

  fun clear() {
    saveSnapshot()
    val layers = frames[currentFrame].layers
    layers.indices.forEach { index -> layers[index] = layers[index].copy(pixels = null) }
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
      frames[currentFrame].layers.copyInto(frame.layers)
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
   * @param boilPhase which one of the [OekakiLineBoil.PHASES_COUNT] variants of the moving lines to use, null to not move them
   * @param unmovedLayer this layer is being drawn on, so its lines must stay where they are
   *
   * @return ARGB pixels without transparency
   * */
  fun compose(frameIndex: Int = currentFrame, boilPhase: Int? = null, unmovedLayer: Int? = null): IntArray {
    val picture = IntArray(width * height) { WHITE }

    frames[frameIndex].layers.forEachIndexed { index, layer ->
      if (layer.pixels == null || !layer.visible) {
        return@forEachIndexed
      }

      val pixels = if (layer.lineBoil && boilPhase != null && index != unmovedLayer) {
        OekakiLineBoil.apply(layer.pixels, width, height, boilPhase)
      } else {
        layer.pixels
      }

      for (pixelIndex in picture.indices) {
        val pixel = pixels[pixelIndex]
        if (pixel != 0) {
          picture[pixelIndex] = blend(picture[pixelIndex], pixel, layer.opacity)
        }
      }
    }

    return picture
  }

  private fun blend(background: Int, pixel: Int, opacity: Int): Int {
    val alpha = (pixel ushr 24) * opacity / MAX_OPACITY
    if (alpha == 0xFF) {
      return pixel
    }

    fun channel(shift: Int): Int {
      val mixed = (pixel shr shift and 0xFF) * alpha + (background shr shift and 0xFF) * (0xFF - alpha)
      return (mixed + 127) / 0xFF shl shift
    }

    return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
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
    lastOpacityLayer = null
  }

  private fun clearHistory() {
    undoHistory.clear()
    redoHistory.clear()
    lastOpacityLayer = null
  }

  /**
   * [color] 0 erases, [tone] is how many pixels of the pattern are painted ([SOLID_TONE] is all of them).
   * */
  data class Brush(val color: Int, val size: Int, val round: Boolean, val tone: Int = SOLID_TONE)

  // The pixels are only changed after beginChange() has made a new copy of them
  private data class Layer(
    val pixels: IntArray? = null,
    val visible: Boolean = true,
    val opacity: Int = MAX_OPACITY,
    val lineBoil: Boolean = false
  ) {
    val isEmpty: Boolean
      get() = pixels == null || pixels.all { pixel -> pixel == 0 }
  }

  private class Frame {
    val layers = Array(LAYERS_COUNT) { Layer() }
    val hasLineBoil: Boolean
      get() = layers.any { layer -> layer.lineBoil && layer.visible && !layer.isEmpty }
  }

  private class Snapshot(val layers: Array<Layer>)

  companion object {
    const val LAYERS_COUNT = 3
    const val MAX_FRAMES = 64
    const val MAX_FPS = 24
    const val MAX_BRUSH_SIZE = 48
    const val SOLID_TONE = 15
    const val MAX_OPACITY = 100
    const val WHITE = -1
    private const val MAX_HISTORY = 40

    private val HALFTONE_PATTERN = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
  }
}
