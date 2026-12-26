package com.github.k1rakishou.chan.features.drawing

import android.util.Base64
import androidx.annotation.StringRes
import com.github.k1rakishou.chan.R
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Open source painting programs that soyjak.st has besides the oekaki. They are web pages but the app has its own copies
 * of them in the assets, nothing is loaded from the internet.
 * */
enum class WebDrawingTool(val directory: String, @StringRes val nameId: Int) {
  Tegaki("tegaki", R.string.drawing_tegaki),
  JsPaint("jspaint", R.string.drawing_js_paint);

  val url: String
    get() = "${WebDrawing.ORIGIN}/$directory/index.html"
}

internal object WebDrawing {
  // ".invalid" can never exist on the internet
  const val ORIGIN = "https://drawing.invalid"

  // What the pages write to the console, see kuroba.js
  const val ATTACH_MESSAGE = "kuroba-drawing:attach"
  const val CLOSE_MESSAGE = "kuroba-drawing:close"

  const val EXPORT_SCRIPT = "window.kurobaExport ? kurobaExport() : ''"
  const val IS_EMPTY_SCRIPT = "!window.kurobaIsEmpty || kurobaIsEmpty()"

  private const val ASSETS_DIRECTORY = "drawing"
  private const val MAX_DATA_URL_LENGTH = 64 * 1024 * 1024
  private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
  private val GIF_MAGIC = "GIF8".toByteArray()

  private val MIME_TYPES = mapOf(
    "html" to "text/html",
    "htm" to "text/html",
    "hhc" to "text/html",
    "js" to "text/javascript",
    "css" to "text/css",
    "txt" to "text/plain",
    "png" to "image/png",
    "gif" to "image/gif",
    "jpg" to "image/jpeg",
    "svg" to "image/svg+xml",
    "ico" to "image/x-icon",
    "wav" to "audio/wav"
  )

  /**
   * @return null when it's not one of the files of the [tool]
   * */
  fun assetPath(tool: WebDrawingTool, url: String): String? {
    val httpUrl = url.toHttpUrlOrNull()
      ?: return null
    val origin = ORIGIN.toHttpUrl()

    if (httpUrl.scheme != origin.scheme || httpUrl.host != origin.host || httpUrl.port != origin.port) {
      return null
    }

    val segments = httpUrl.pathSegments
    if (segments.first() != tool.directory || segments.any { segment -> !isFileName(segment) }) {
      return null
    }

    return "$ASSETS_DIRECTORY/${segments.joinToString("/")}"
  }

  private fun isFileName(segment: String): Boolean {
    return segment.isNotEmpty() && segment != "." && segment != ".." && '/' !in segment && '\\' !in segment
  }

  fun mimeType(path: String): String {
    return MIME_TYPES[path.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
  }

  /**
   * @param scriptResult is what [EXPORT_SCRIPT] has returned: a data url as a JSON string
   * @return null if there is no image in it
   * */
  fun parseExportedImage(scriptResult: String?): Image? {
    if (scriptResult == null || scriptResult.length > MAX_DATA_URL_LENGTH) {
      return null
    }

    val bytes = try {
      val dataUrl = JsonParser.parseString(scriptResult).takeIf { element -> element.isJsonPrimitive }?.asString
      Base64.decode(dataUrl.orEmpty().substringAfter(";base64,", ""), Base64.DEFAULT)
    } catch (ignored: RuntimeException) {
      return null
    }

    return when {
      bytes.startsWith(PNG_MAGIC) -> Image(bytes, isGif = false)
      bytes.startsWith(GIF_MAGIC) -> Image(bytes, isGif = true)
      else -> null
    }
  }

  private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    return size > prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }
  }

  class Image(val bytes: ByteArray, val isGif: Boolean)
}
