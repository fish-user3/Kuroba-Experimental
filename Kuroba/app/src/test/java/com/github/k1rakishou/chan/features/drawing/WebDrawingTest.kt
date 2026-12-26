package com.github.k1rakishou.chan.features.drawing

import android.app.Application
import android.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WebDrawingTest {
  private val assets = File("src/main/assets")

  @Test
  fun `only files of the tool are available`() {
    val tool = WebDrawingTool.JsPaint
    assertEquals("drawing/jspaint/index.html", WebDrawing.assetPath(tool, tool.url))
    assertEquals("drawing/jspaint/src/\$Box.js", WebDrawing.assetPath(tool, "https://drawing.invalid/jspaint/src/\$Box.js?1#2"))

    listOf(
      "https://soyjak.st/jspaint/index.html",
      "http://drawing.invalid/jspaint/index.html",
      "https://drawing.invalid:8443/jspaint/index.html",
      "https://drawing.invalid/tegaki/index.html",
      "https://drawing.invalid/jspaint/../html/license.html",
      "https://drawing.invalid/jspaint/%2e%2e/%2e%2e/html/license.html",
      "https://drawing.invalid/jspaint/..%2f..%2fhtml/license.html",
      "https://drawing.invalid/jspaint/..%5c..%5chtml",
      "https://drawing.invalid/jspaint/",
      "https://drawing.invalid/",
      "file:///android_asset/drawing/jspaint/index.html",
      "about:blank"
    ).forEach { url -> assertNull(url, WebDrawing.assetPath(tool, url)) }
  }

  @Test
  fun `the pages can't load anything from the internet`() {
    WebDrawingTool.entries.forEach { tool ->
      val page = File(assets, WebDrawing.assetPath(tool, tool.url)!!).readText()
      val policy = page.substringAfter("Content-Security-Policy").substringBefore("\">")

      assertTrue(policy.contains("default-src 'none'"))
      assertFalse(policy.contains("http"))

      Regex("<(?:script|link)[^>]*(?:src|href)=\"([^\"#:]+)\"").findAll(page.replace(Regex("(?s)<!--.*?-->"), ""))
        .map { match -> match.groupValues[1] }
        .forEach { path -> assertTrue(path, File(assets, "drawing/${tool.directory}/$path").isFile) }
    }
  }

  @Test
  fun `exported images`() {
    val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3)
    val image = WebDrawing.parseExportedImage("\"data:image/png;base64,${encode(png)}\"")
    assertArrayEquals(png, image?.bytes)
    assertEquals(false, image?.isGif)

    assertEquals(true, WebDrawing.parseExportedImage("\"data:image/gif;base64,${encode("GIF89a".toByteArray())}\"")?.isGif)

    listOf(null, "null", "\"\"", "{}", "\"data:image/png;base64,***\"", "\"data:text/html;base64,${encode("<html>".toByteArray())}\"")
      .forEach { result -> assertNull(result, WebDrawing.parseExportedImage(result)) }
  }

  private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
