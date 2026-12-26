package com.github.k1rakishou.chan.core.cache.downloader

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkDownloaderTest {
  @Test
  fun `parts of a file with a different size are not used`() {
    assertTrue(ChunkDownloader.isExpectedPart(response(206, "bytes 0-99/1234"), 1234L))
    assertTrue(ChunkDownloader.isExpectedPart(response(206, "bytes 0-99/*"), 1234L))
    assertTrue(ChunkDownloader.isExpectedPart(response(206, null), 1234L))

    assertFalse(ChunkDownloader.isExpectedPart(response(206, "bytes 0-99/1500"), 1234L))
    // The server ignored the range and has sent the whole file
    assertFalse(ChunkDownloader.isExpectedPart(response(200, null), 1234L))
  }

  private fun response(code: Int, contentRange: String?): Response {
    val builder = Response.Builder()
      .request(Request.Builder().url("https://example.com/1.png").build())
      .protocol(Protocol.HTTP_1_1)
      .code(code)
      .message("")

    if (contentRange != null) {
      builder.header("Content-Range", contentRange)
    }

    return builder.build()
  }
}
