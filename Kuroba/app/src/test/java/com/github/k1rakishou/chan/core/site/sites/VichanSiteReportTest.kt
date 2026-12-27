package com.github.k1rakishou.chan.core.site.sites

import com.github.k1rakishou.chan.core.site.common.vichan.VichanSiteReport
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VichanSiteReportTest {
  @Test
  fun `report has the parts of the scripts about posting`() {
    val script = "a".repeat(5000) + "mccaptcha-container" + "b".repeat(5000) + "upload_voice" + "c".repeat(5000)
    val snippets = VichanSiteReport.scriptSnippets(script)
    assertTrue(snippets.contains("mccaptcha-container") && snippets.contains("upload_voice"))
    assertTrue(snippets.length < 3200)
    assertEquals("", VichanSiteReport.scriptSnippets("nothing here"))
    assertTrue(VichanSiteReport.scriptSnippets("turnstile ".repeat(50_000)).length <= 15_000)
  }

  @Test
  fun `site report has no private data`() {
    val html = """
      <a href="/soy/index.html" title="soyjaks">soy</a><a href="https://other.example/x/">x</a>
      <form name="post" action="/post.php"><input type="hidden" name="hash" value="secret1">
      <textarea name="body">secret2</textarea><input type="submit" name="post" value="New Reply"></form>
      <div id="new-captcha"><input name="token" value="secret3"></div>
    """
    val report = VichanSiteReport.describeHtml(Jsoup.parse(html, "https://soyjak.st/soy/thread/1.html"))

    assertFalse(report.contains("secret"))
    assertTrue(report.contains("boards: [soy (soyjaks)]"))
    assertTrue(report.contains("New Reply"))
    assertTrue(report.contains("new-captcha"))
    assertEquals("a [ip] b [ip] 12:30:45", VichanSiteReport.removeIpAddresses("a 1.2.3.4 b 2001:db8:0:1:2:3:4:5 12:30:45"))
  }
}
