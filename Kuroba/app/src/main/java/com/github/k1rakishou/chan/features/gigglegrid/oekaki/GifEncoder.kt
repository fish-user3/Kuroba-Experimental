package com.github.k1rakishou.chan.features.gigglegrid.oekaki

import java.io.ByteArrayOutputStream

/**
 * Makes an endlessly looped animation out of ARGB frames of the same size.
 * */
object GifEncoder {
  private const val MAX_COLORS = 256
  private const val MAX_BLOCK_SIZE = 255
  private const val MAX_CODE_SIZE = 12
  private const val LZW_MIN_CODE_SIZE = 8

  fun encode(width: Int, height: Int, frames: List<IntArray>, delayCentiseconds: Int): ByteArray {
    val colors = LinkedHashMap<Int, Int>()
    // Must be the same for every frame to not blink
    val reduceColors = frames.any { frame ->
      frame.any { pixel ->
        colors.getOrPut(pixel and 0xFFFFFF) { colors.size }
        return@any colors.size > MAX_COLORS
      }
    }

    if (reduceColors) {
      colors.clear()
      repeat(MAX_COLORS) { index -> colors[reducedColor(index)] = index }
    }

    val output = ByteArrayOutputStream()
    output.write("GIF89a".toByteArray(Charsets.US_ASCII))
    output.writeShort(width)
    output.writeShort(height)
    // Global color table of 256 colors
    output.write(0xF7)
    output.write(0)
    output.write(0)

    val palette = colors.keys.toIntArray().copyOf(MAX_COLORS)
    palette.forEach { color ->
      output.write(color shr 16)
      output.write(color shr 8)
      output.write(color)
    }

    output.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
    output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
    output.write(byteArrayOf(3, 1, 0, 0, 0))

    frames.forEach { frame ->
      output.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0x04))
      output.writeShort(delayCentiseconds)
      output.write(0)
      output.write(0)

      output.write(0x2C)
      output.writeShort(0)
      output.writeShort(0)
      output.writeShort(width)
      output.writeShort(height)
      output.write(0)

      val indexes = ByteArray(frame.size) { index ->
        val color = frame[index] and 0xFFFFFF
        val paletteIndex = if (reduceColors) reducedColorIndex(color) else colors.getValue(color)
        return@ByteArray paletteIndex.toByte()
      }

      output.write(LZW_MIN_CODE_SIZE)
      val compressed = compress(indexes)
      for (start in compressed.indices step MAX_BLOCK_SIZE) {
        val blockSize = (compressed.size - start).coerceAtMost(MAX_BLOCK_SIZE)
        output.write(blockSize)
        output.write(compressed, start, blockSize)
      }
      output.write(0)
    }

    output.write(0x3B)
    return output.toByteArray()
  }

  // 3 bits for red and green, 2 bits for blue
  private fun reducedColorIndex(color: Int): Int {
    val red = ((color shr 16 and 0xFF) * 7 + 127) / 255
    val green = ((color shr 8 and 0xFF) * 7 + 127) / 255
    val blue = ((color and 0xFF) * 3 + 127) / 255
    return (red shl 5) or (green shl 2) or blue
  }

  private fun reducedColor(index: Int): Int {
    val red = (index shr 5) * 255 / 7
    val green = (index shr 2 and 7) * 255 / 7
    val blue = (index and 3) * 255 / 3
    return (red shl 16) or (green shl 8) or blue
  }

  private fun compress(pixels: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()
    val clearCode = 1 shl LZW_MIN_CODE_SIZE
    val endCode = clearCode + 1
    // (prefix code, next pixel) -> code
    val codes = HashMap<Int, Int>()
    var nextCode = endCode + 1
    var codeSize = LZW_MIN_CODE_SIZE + 1
    var bits = 0
    var bitsCount = 0

    fun writeCode(code: Int) {
      bits = bits or (code shl bitsCount)
      bitsCount += codeSize

      while (bitsCount >= 8) {
        output.write(bits and 0xFF)
        bits = bits ushr 8
        bitsCount -= 8
      }
    }

    writeCode(clearCode)

    if (pixels.isNotEmpty()) {
      var prefix = pixels[0].toInt() and 0xFF

      for (index in 1 until pixels.size) {
        val pixel = pixels[index].toInt() and 0xFF
        val key = (prefix shl 8) or pixel
        val code = codes[key]

        if (code != null) {
          prefix = code
          continue
        }

        writeCode(prefix)

        if (nextCode < (1 shl MAX_CODE_SIZE)) {
          codes[key] = nextCode++
          if (nextCode > (1 shl codeSize) && codeSize < MAX_CODE_SIZE) {
            codeSize++
          }
        } else {
          writeCode(clearCode)
          codes.clear()
          nextCode = endCode + 1
          codeSize = LZW_MIN_CODE_SIZE + 1
        }

        prefix = pixel
      }

      writeCode(prefix)
    }

    writeCode(endCode)
    if (bitsCount > 0) {
      output.write(bits and 0xFF)
    }

    return output.toByteArray()
  }

  private fun ByteArrayOutputStream.writeShort(value: Int) {
    write(value and 0xFF)
    write(value shr 8 and 0xFF)
  }
}
