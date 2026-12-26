package com.github.k1rakishou.chan.features.gigglegrid.oekaki

import kotlin.math.floor

/**
 * Makes the lines look like they were drawn anew in every frame: the pixels are moved a bit with the same noise as on
 * the site.
 * */
object OekakiLineBoil {
  const val PHASES_COUNT = 3
  const val PHASE_DURATION_MS = 222L
  private const val CELL_SIZE = 24
  private const val GRID_SIZE = 60

  private val noise: List<ByteArray> by lazy { List(PHASES_COUNT) { phase -> createNoise(phase) } }

  private fun createNoise(phase: Int): ByteArray {
    val result = ByteArray(GRID_SIZE * GRID_SIZE * 2)
    var state = (2_654_435_769L + phase * 1_812_433_253L).toInt()

    fun offset(value: Int): Byte = when (value and 7) {
      0 -> -1
      1 -> 1
      else -> 0
    }

    for (index in 0 until GRID_SIZE * GRID_SIZE) {
      state = state xor (state shl 13)
      state = state xor (state ushr 17)
      state = state xor (state shl 5)
      result[index * 2] = offset(state)
      result[index * 2 + 1] = offset(state ushr 3)
    }

    return result
  }

  fun apply(pixels: IntArray, width: Int, height: Int, phase: Int): IntArray {
    val grid = noise[phase.mod(PHASES_COUNT)]
    val result = IntArray(pixels.size)

    for (y in 0 until height) {
      for (x in 0 until width) {
        val offsetX = offsetAt(grid, x, y, channel = 0)
        val offsetY = offsetAt(grid, x, y, channel = 1)
        result[y * width + x] = if (offsetX == 0f && offsetY == 0f) {
          pixels[y * width + x]
        } else {
          sample(pixels, width, height, x - offsetX, y - offsetY)
        }
      }
    }

    return result
  }

  private fun offsetAt(grid: ByteArray, x: Int, y: Int, channel: Int): Float {
    val gridX = (x - CELL_SIZE / 2) / CELL_SIZE.toFloat()
    val gridY = (y - CELL_SIZE / 2) / CELL_SIZE.toFloat()
    val left = floor(gridX).toInt()
    val top = floor(gridY).toInt()

    fun at(cellX: Int, cellY: Int): Float {
      val column = cellX.coerceIn(0, GRID_SIZE - 1)
      val row = cellY.coerceIn(0, GRID_SIZE - 1)
      return grid[(row * GRID_SIZE + column) * 2 + channel].toFloat()
    }

    val upper = mix(at(left, top), at(left + 1, top), gridX - left)
    val lower = mix(at(left, top + 1), at(left + 1, top + 1), gridX - left)
    return mix(upper, lower, gridY - top)
  }

  private fun mix(from: Float, to: Float, position: Float): Float = from + (to - from) * position

  // Mixes four pixels, transparent ones have no color
  private fun sample(pixels: IntArray, width: Int, height: Int, x: Float, y: Float): Int {
    val left = floor(x).toInt()
    val top = floor(y).toInt()
    var alpha = 0f
    var red = 0f
    var green = 0f
    var blue = 0f

    for (row in 0..1) {
      for (column in 0..1) {
        val pixelX = left + column
        val pixelY = top + row
        if (pixelX !in 0 until width || pixelY !in 0 until height) {
          continue
        }

        val pixel = pixels[pixelY * width + pixelX]
        val weightX = if (column == 0) 1 - (x - left) else x - left
        val weightY = if (row == 0) 1 - (y - top) else y - top
        val weight = weightX * weightY * (pixel ushr 24)
        alpha += weight
        red += weight * (pixel shr 16 and 0xFF)
        green += weight * (pixel shr 8 and 0xFF)
        blue += weight * (pixel and 0xFF)
      }
    }

    if (alpha < 0.5f) {
      return 0
    }

    fun channel(sum: Float): Int = (sum / alpha + 0.5f).toInt().coerceAtMost(0xFF)
    return ((alpha + 0.5f).toInt().coerceAtMost(0xFF) shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
  }
}
