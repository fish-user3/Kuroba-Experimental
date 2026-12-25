package com.github.k1rakishou.chan.core.site.sites

import com.github.k1rakishou.chan.core.site.common.vichan.VichanFormActions
import com.github.k1rakishou.chan.core.site.common.vichan.VichanThumbnailUrls
import com.github.k1rakishou.chan.core.site.http.addOriginHeader
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.common.CookieBuilder
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitePostPageTest {
  @Test
  fun `origin header`() {
    val request = Request.Builder().url("https://boymoder.win/api").addOriginHeader("https://boymoder.win/a?b".toHttpUrl())
    assertEquals("https://boymoder.win", request.build().header("Origin"))
  }

  @Test
  fun `posted url`() {
    val newThread = page(0)
    assertEquals(SitePostPage.Result(12, 34), newThread.parsePostedUrl("https://soyjak.st/soy/thread/12.html#34".toHttpUrl()))
    assertEquals(SitePostPage.Result(12, 0), newThread.parsePostedUrl("https://soyjak.st/soy/thread/12.html#q34".toHttpUrl()))
    assertNull(newThread.parsePostedUrl("https://soyjak.st/post.php".toHttpUrl()))
    assertNull(newThread.parsePostedUrl("https://soyjak.st/qa/thread/12.html#34".toHttpUrl()))

    val reply = page(12)
    assertEquals(SitePostPage.Result(12, 34), reply.parsePostedUrl("https://soyjak.st/soy/thread/12.html#34".toHttpUrl()))
    assertNull(reply.parsePostedUrl("https://soyjak.st/soy/thread/13.html#34".toHttpUrl()))
  }

  private fun page(threadNo: Long): SitePostPage {
    return SitePostPage("https://soyjak.st/soy/".toHttpUrl(), "soy", threadNo, emptyMap(), emptyList(), false, null) {}
  }

  @Test
  fun `a sent post doesn't count as another one`() {
    val first = ChanDescriptor.ThreadDescriptor.create("Soyjak.st", "soy", 12)
    val second = ChanDescriptor.ThreadDescriptor.create("Soyjak.st", "soy", 13)
    val solution = CaptchaSolution.ChallengeWithSolution("posted_on_site_page", first.toString(), "12/34")

    assertEquals(SitePostPage.Result(12, 34), VichanFormActions.postedOnSitePage(solution, first))
    assertNull(VichanFormActions.postedOnSitePage(solution, second))
    assertFalse(VichanFormActions.isPostedOnSitePage(CaptchaSolution.SimpleTokenSolution("a")))
  }

  @Test
  fun `cookies without a name are ignored`() {
    assertEquals("a=1; b=2", CookieBuilder("a=1; x; b=2").build())
  }

  @Test
  fun `the text of the post can't get out of the script`() {
    val script = SitePostPage.fillFormScript(mapOf("body" to "\"});alert(1);//</script>\n\u2028"), false, false)
    assertFalse(script.contains("\"});alert(1)") && !script.contains("\\\"});alert(1)"))
    assertFalse(script.contains("</script>"))
    assertFalse(script.contains("\u2028"))
  }

  @Test
  fun `file names`() {
    assertEquals("_etc_a b.png", SitePostPage.sanitizeFileName("../etc/a b.png"))
    assertEquals("file", SitePostPage.sanitizeFileName(".."))
    val longName = SitePostPage.sanitizeFileName("\u3042".repeat(200) + ".png")
    assertTrue(longName.endsWith("\u3042.png") && longName.toByteArray().size <= 255)
  }

  @Test
  fun `thumbnail extensions are remembered`() {
    val urls = VichanThumbnailUrls()
    val first = "https://soyjak.st/q/thumb/1.jpeg".toHttpUrl()
    assertEquals(first, urls.candidates(first).first())
    assertEquals(5, urls.candidates(first).size)

    urls.onFound(first, "https://soyjak.st/q/thumb/1.png".toHttpUrl())
    assertEquals("https://soyjak.st/q/thumb/2.png", urls.candidates("https://soyjak.st/q/thumb/2.jpeg".toHttpUrl()).first().toString())

    val full = "https://soyjak.st/q/src/1.jpeg".toHttpUrl()
    assertEquals(listOf(full), urls.candidates(full))
  }
}
