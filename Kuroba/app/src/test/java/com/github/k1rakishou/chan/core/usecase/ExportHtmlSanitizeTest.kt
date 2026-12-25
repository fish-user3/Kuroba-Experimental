package com.github.k1rakishou.chan.core.usecase

import com.github.k1rakishou.chan.core.usecase.ExportDownloadedThreadAsHtmlUseCase.Companion.escapeHtml
import com.github.k1rakishou.chan.core.usecase.ExportDownloadedThreadAsHtmlUseCase.Companion.sanitizeCommentHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ExportHtmlSanitizeTest {
  @Test
  fun `subjects and file names are escaped`() {
    val escaped = escapeHtml("<img src=x onerror=alert(1)>\" onclick=\"x")
    assertFalse(escaped.contains("<"))
    assertFalse(escaped.contains("\""))
  }

  @Test
  fun `comments can not contain scripts`() {
    listOf(
      "<script>alert(1)</script>",
      "<img src=x onerror=alert(1)>",
      "<svg onload=alert(1)>",
      "<iframe src=https://evil.example></iframe>",
      "<a href=\"javascript:alert(1)\">x</a>",
      "<span style=\"x\" onmouseover=\"alert(1)\">x</span>"
    ).forEach { html ->
      val clean = sanitizeCommentHtml(html)
      assertFalse(clean, Regex("<script|<img|<svg|<iframe|javascript:|onerror|onload|onmouseover").containsMatchIn(clean))
    }
  }

  @Test
  fun `emotes are exported as text`() {
    assertEquals("a [laugh]", sanitizeCommentHtml("a <img class=\"emote\" src=\"/emote/1\" alt=\"[laugh]\">"))
  }

  @Test
  fun `normal comments are kept`() {
    val comment = "<a href=\"#p1\" class=\"quotelink\">&gt;&gt;1</a><br><span class=\"quote\">&gt;hi</span>"
    assertEquals(comment, sanitizeCommentHtml(comment))
  }
}
