package com.github.k1rakishou.chan.features.gigglegrid.oekaki

/**
 * Picks the colors of a gif. All colors are kept if there are not too many of them, otherwise similar ones are merged
 * and the most used ones are kept.
 * */
internal class GifPalette {
  private val exactColors = LinkedHashMap<Int, Int>()

  // The last one is the count
  private val sums = Array(4) { LongArray(BUCKETS_COUNT) }
  private var bucketIndexes = IntArray(0)

  var colors = IntArray(0)
    private set

  fun addPixels(pixels: IntArray) {
    pixels.forEach { pixel ->
      if (exactColors.size <= GifEncoder.MAX_COLORS) {
        exactColors.getOrPut(pixel and 0xFFFFFF) { exactColors.size }
      }

      val bucket = bucketOf(pixel)
      sums[0][bucket] += (pixel shr 16 and 0xFF).toLong()
      sums[1][bucket] += (pixel shr 8 and 0xFF).toLong()
      sums[2][bucket] += (pixel and 0xFF).toLong()
      sums[3][bucket]++
    }
  }

  fun build() {
    if (exactColors.size <= GifEncoder.MAX_COLORS) {
      colors = exactColors.keys.toIntArray()
      return
    }

    val counts = sums[3]
    colors = counts.indices
      .filter { bucket -> counts[bucket] > 0 }
      .sortedByDescending { bucket -> counts[bucket] }
      .take(GifEncoder.MAX_COLORS)
      .map { bucket -> averageColor(bucket) }
      .toIntArray()

    bucketIndexes = IntArray(BUCKETS_COUNT) { bucket -> if (counts[bucket] > 0) closestColor(averageColor(bucket)) else 0 }
  }

  fun indexOf(pixel: Int): Int {
    return if (bucketIndexes.isEmpty()) {
      exactColors.getValue(pixel and 0xFFFFFF)
    } else {
      bucketIndexes[bucketOf(pixel)]
    }
  }

  private fun averageColor(bucket: Int): Int {
    fun channel(index: Int): Int = ((sums[index][bucket] + sums[3][bucket] / 2) / sums[3][bucket]).toInt()
    return (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
  }

  private fun closestColor(color: Int): Int {
    var closest = 0
    var closestDistance = Int.MAX_VALUE

    colors.forEachIndexed { index, other ->
      val red = (color shr 16 and 0xFF) - (other shr 16 and 0xFF)
      val green = (color shr 8 and 0xFF) - (other shr 8 and 0xFF)
      val blue = (color and 0xFF) - (other and 0xFF)
      val distance = red * red + green * green + blue * blue
      if (distance < closestDistance) {
        closest = index
        closestDistance = distance
      }
    }

    return closest
  }

  // 5 bits for every channel
  private fun bucketOf(pixel: Int): Int {
    return (pixel shr 9 and 0x7C00) or (pixel shr 6 and 0x3E0) or (pixel shr 3 and 0x1F)
  }

  companion object {
    private const val BUCKETS_COUNT = 1 shl 15
  }
}
