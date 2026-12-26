package com.github.k1rakishou.chan.features.gigglegrid.oekaki

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Makes an endlessly looped animation out of ARGB frames of the same size. The frames are only created when they are
 * needed (twice each) because all of them may not fit into the memory.
 * */
object GifEncoder {
  internal const val MAX_COLORS = 256
  private const val MAX_BLOCK_SIZE = 255
  private const val MAX_CODE_SIZE = 12
  private const val LZW_MIN_CODE_SIZE = 8

  class Frame(val delayCentiseconds: Int, val createPixels: () -> IntArray)

  /**
   * @param scale how many times the pixels are repeated in both directions
   * */
  fun encode(width: Int, height: Int, frames: List<Frame>, output: OutputStream, scale: Int = 1) {
    // Must be the same for every frame to not blink
    val palette = GifPalette()
    frames.forEach { frame -> palette.addPixels(frame.createPixels()) }
    palette.build()

    output.write("GIF89a".toByteArray(Charsets.US_ASCII))
    output.writeShort(width * scale)
    output.writeShort(height * scale)
    // Global color table of 256 colors
    output.write(0xF7)
    output.write(0)
    output.write(0)

    palette.colors.copyOf(MAX_COLORS).forEach { color ->
      output.write(color shr 16)
      output.write(color shr 8)
      output.write(color)
    }

    output.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
    output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
    output.write(byteArrayOf(3, 1, 0, 0, 0))

    frames.forEach { frame ->
      output.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0x04))
      output.writeShort(frame.delayCentiseconds)
      output.write(0)
      output.write(0)

      output.write(0x2C)
      output.writeShort(0)
      output.writeShort(0)
      output.writeShort(width * scale)
      output.writeShort(height * scale)
      output.write(0)

      val pixels = frame.createPixels()
      val indexes = ByteArray(width * scale * height * scale) { index ->
        val x = index % (width * scale) / scale
        val y = index / (width * scale) / scale
        return@ByteArray palette.indexOf(pixels[y * width + x]).toByte()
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

  private fun OutputStream.writeShort(value: Int) {
    write(value and 0xFF)
    write(value shr 8 and 0xFF)
  }
}
