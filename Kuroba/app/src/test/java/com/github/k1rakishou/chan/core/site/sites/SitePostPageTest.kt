package com.github.k1rakishou.chan.core.site.sites

import com.github.k1rakishou.chan.core.site.common.vichan.VichanCommentParser
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPoll
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPostDraft
import com.github.k1rakishou.chan.core.site.common.vichan.VichanThumbnailUrls
import com.github.k1rakishou.chan.core.site.http.addOriginHeader
import com.github.k1rakishou.chan.core.site.sites.vichan.soyjakst.SoyjakStApi
import com.github.k1rakishou.chan.features.view.media.element.UnsupportedMediaView
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.SitePageReport
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostSolution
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
    return SitePostPage(
      url = "https://soyjak.st/soy/".toHttpUrl(),
      form = SitePostPage.Form.Vichan,
      boardCode = "soy",
      threadNo = threadNo,
      fields = emptyMap(),
      files = emptyList(),
      spoiler = false,
      cookies = null
    ) {}
  }

  private val chan4Form = SitePostPage.Form("com", "resto", null, "https://sys.4chan.org/g/post".toHttpUrl())

  @Test
  fun `page of 4chan`() {
    val page = SitePostPage(
      url = "https://boards.4chan.org/g/thread/12".toHttpUrl(),
      form = chan4Form,
      boardCode = "g",
      threadNo = 12,
      fields = emptyMap(),
      files = emptyList(),
      spoiler = false,
      cookies = null
    ) {}
    assertTrue(page.captchaInApp)
    assertFalse(page(12).captchaInApp)
    assertTrue(page.isPostRequest("https://sys.4chan.org/g/post".toHttpUrl()))
    assertFalse(page.isPostRequest("https://sys.4chan.org/captcha?board=g".toHttpUrl()))
    assertFalse(page.isPostRequest("https://evil.example/g/post".toHttpUrl()))
    assertTrue(page.isAnswerPage("https://sys.4chan.org/g/post".toHttpUrl()))
    assertFalse(page.isAnswerPage("http://sys.4chan.org/g/post".toHttpUrl()))
    assertFalse(page.isSitePage("https://sys.4chan.org/g/post".toHttpUrl()))
    assertFalse(page(12).isAnswerPage("https://sys.4chan.org/g/post".toHttpUrl()))
    assertTrue(page(12).isPostRequest("https://soyjak.st/post.php".toHttpUrl()))
  }

  @Test
  fun `answer of 4chan`() {
    assertEquals(
      SitePostPage.Answer.Posted(SitePostPage.Result(12, 34)),
      SitePostPage.parseAnswer("""{"thread":"12","no":"34"}""")
    )
    // New thread
    assertEquals(
      SitePostPage.Answer.Posted(SitePostPage.Result(34, 34)),
      SitePostPage.parseAnswer("""{"thread":"0","no":"34"}""")
    )
    assertEquals(SitePostPage.Answer.Error("Flood"), SitePostPage.parseAnswer("""{"error":"Flood"}"""))
    listOf(null, "null", "", "[", "[]", """{"error":""}""", """{"thread":{},"no":[]}""", """{"thread":"0","no":"0"}""")
      .forEach { json -> assertEquals(SitePostPage.Answer.Unknown, SitePostPage.parseAnswer(json)) }
  }

  @Test
  fun `answers about other threads and requests of other sites are ignored`() {
    val page = page(12)
    assertTrue(page.isExpectedAnswer(SitePostPage.Result(12, 34)))
    assertFalse(page.isExpectedAnswer(SitePostPage.Result(13, 34)))
    assertTrue(page(0).isExpectedAnswer(SitePostPage.Result(34, 34)))

    listOf(null, "https://soyjak.st", "https://soyjak.st/soy/index.html")
      .forEach { origin -> assertTrue(page.isSentBySite(origin)) }
    listOf("null", "", "https://ads.example", "http://soyjak.st", "https://soyjak.st.example/")
      .forEach { origin -> assertFalse(page.isSentBySite(origin)) }
  }

  @Test
  fun `a sent post doesn't count as another one`() {
    val first = ChanDescriptor.ThreadDescriptor.create("Soyjak.st", "soy", 12)
    val second = ChanDescriptor.ThreadDescriptor.create("Soyjak.st", "soy", 13)
    val solution = CaptchaSolution.ChallengeWithSolution("posted_on_site_page", first.toString(), "12/34")

    assertEquals(SitePostPage.Result(12, 34), SitePostSolution.parse(solution, first))
    assertNull(SitePostSolution.parse(solution, second))
    assertFalse(SitePostSolution.isPostedOnSitePage(CaptchaSolution.SimpleTokenSolution("a")))
  }

  @Test
  fun `cookies without a name are ignored`() {
    assertEquals("a=1; b=2", CookieBuilder("a=1; x; b=2").build())
  }

  @Test
  fun `the text of the post can't get out of the script`() {
    val script = SitePostPage.fillFormScript(mapOf("body" to "\"});alert(1);//</script>\n\u2028"), false, false, "soy", 1L)
    assertFalse(script.contains("\"});alert(1)") && !script.contains("\\\"});alert(1)"))
    assertFalse(script.contains("</script>"))
    assertFalse(script.contains("\u2028"))
  }

  @Test
  fun `the styles are valid`() {
    val script = SitePostPage.fillFormScript(emptyMap(), false, false, "soy", 12L)
    val css = script.lines().single { line -> line.contains("html.kuroba-form-only") }
    var depth = 0
    css.substring(css.indexOf("html.kuroba-form-only"), css.lastIndexOf("}\"") + 1).forEach { char ->
      if (char == '{') depth++ else if (char == '}') depth--
      assertTrue(depth in 0..1)
    }
    assertEquals(0, depth)
  }

  @Test
  fun `position of the send button`() {
    val button = SitePostPage.parseSendButton("""{"state":"ready","captcha":false,"x":0.25,"y":0.5}""")
    assertEquals(0.25f to 0.5f, button.position)
    assertFalse(button.isCaptchaShown)

    assertTrue(SitePostPage.parseSendButton("""{"state":"disabled","captcha":true}""").isCaptchaShown)
    assertTrue(SitePostPage.parseSendButton("""{"state":"popup"}""").isPopupShown)
    listOf(
      null, "null", "1", "{", """{"state":"disabled","x":0.5,"y":0.5}""", """{"state":"ready","x":2,"y":0.5}""",
      """{"state":"ready","x":"NaN","y":0.5}""", """{"state":"ready","x":{},"y":[]}"""
    ).forEach { json -> assertEquals(json, null, SitePostPage.parseSendButton(json).position) }
  }

  @Test
  fun `messages of the site are cleaned`() {
    assertEquals("a b", SitePostPage.cleanError("\u202e a\u200b\nb "))
    assertEquals(300, SitePostPage.cleanError("a".repeat(5000)).length)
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

  @Test
  fun `scripts only run on the site`() {
    val script = SitePostPage.onlyOnSite("https://soyjak.st/soy".toHttpUrl(), "true")
    assertEquals("if (location.origin === \"https://soyjak.st\") { true }", script)
    assertTrue(SitePostPage.onlyOnSite("https://example.com:8443/".toHttpUrl(), "true").contains("\"https://example.com:8443\""))
  }

  @Test
  fun `huge texts are cut`() {
    assertEquals("a\nb", UnsupportedMediaView.textToShow("a\nb", "cut"))
    assertEquals(" ", UnsupportedMediaView.textToShow("", "cut"))

    val longLine = UnsupportedMediaView.textToShow("x".repeat(500_000), "cut")
    assertTrue(longLine.endsWith("\n\ncut") && longLine.lines().all { line -> line.length <= 1000 })
    assertTrue(UnsupportedMediaView.textToShow("\n".repeat(500_000), "cut").lines().size <= 2002)
  }

  @Test
  fun `embeds and extra parts of the form`() {
    val html = """<div class="video-container" data-video="VzSFshENl3I"><a href="https://youtu.be/VzSFshENl3I">x</a></div>"""
    assertEquals("https://youtu.be/VzSFshENl3I", SoyjakStApi.embeddedVideoUrl(html))
    assertNull(SoyjakStApi.embeddedVideoUrl("""<div data-video="&quot;><script>"></div>"""))

    val draft = VichanPostDraft(embedUrl = "https://youtu.be/VzSFshENl3I", poll = VichanPoll(listOf("a", "b")))
    assertEquals(listOf("upload-embed", "upload-poll"), draft.formActions)
    assertNull(VichanPostDraft.parseEmbedUrl("javascript:alert(1)"))
    assertNull(VichanPostDraft.parseEmbedUrl("https://example.com/" + "a".repeat(200)))
  }

  @Test
  fun `polls of vichan`() {
    assertNull(VichanPoll.create(listOf("a", " ", ""), false, false, false, ""))
    val poll = VichanPoll.create(listOf(" a ", "", "\"]);alert(1);//</script>"), true, false, false, " 2 days ")!!
    assertEquals(2, poll.choices.size)
    assertEquals("a" to "2 days", poll.choices.first() to poll.expires)

    val script = SitePostPage.fillPollScript(poll)
    assertFalse(script.contains("</script>"))
    assertFalse(Regex("(?<!\\\\)\"\\]\\);alert").containsMatchIn(script))

    assertEquals(123L, VichanCommentParser.pollIdOrNull("/poll.php?id=123"))
    listOf("/poll.php?id=1&x=2", "https://example.com/poll.php?id=1", "/poll.php?id=").forEach { link ->
      assertNull(VichanCommentParser.pollIdOrNull(link))
    }

    val html = "<input value=\"0123456789abcdef0123456789abcdef\"> 10.20.30.40 <b>Choice</b> 12"
    assertEquals("<input value=\"(removed)\"> (removed) <b>Choice</b> 12", SitePageReport.cleanHtml(html))
  }

  @Test
  fun `the solution of the captcha can not end the script`() {
    val script = SitePostPage.captchaScript(mapOf("t-response" to "\"});alert(1);//</script>"))
    assertTrue(script.contains("t-response"))
    // The quote has to be escaped everywhere
    assertFalse(Regex("(?<!\\\\)\"\\}\\);alert").containsMatchIn(script))
    assertTrue(script.contains("\\\"});alert(1)"))
    assertFalse(script.contains("</script>"))
  }

  @Test
  fun `only captchas that the app can show are not left to the page`() {
    fun parse(json: String) = SitePostPage.parseCaptcha(com.google.gson.Gson().toJson(json))

    assertNull(SitePostPage.parseCaptcha(null))
    assertNull(SitePostPage.parseCaptcha("null"))
    assertNull(parse(""))
    val json = """{"challenge":"a","ttl":120,"tasks":[{"str":"Pick","items":["b"]}]}"""
    assertEquals(json, parse(json)!!.json)
    assertTrue(parse(json)!!.isSupported)
    assertTrue(parse("""{"error":"You have to wait a while before doing this again","cd":5}""")!!.isSupported)
    assertFalse(parse("""{"mpcd":1,"sitekey":"a"}""")!!.isSupported)
    assertFalse(parse("""{"challenge":"a","extTask":{"mode":1}}""")!!.isSupported)
    assertFalse(parse("[]")!!.isSupported)
    assertFalse(parse("{")!!.isSupported)
  }

  @Test
  fun `reports contain no parameters of urls`() {
    assertEquals("sys.4chan.org/captcha", SitePageReport.shortUrl("https://sys.4chan.org/captcha?ticket=secret&board=g"))
    assertEquals("boards.4chan.org/g/thread/N", SitePageReport.shortUrl("https://boards.4chan.org/g/thread/123456#p1"))
    assertEquals(
      "Failed to load sys.4chan.org/captcha (blocked)",
      SitePageReport.cleanMessage("Failed to load https://sys.4chan.org/captcha?ticket=secret (blocked)")
    )

    val report = SitePageReport(currentTime = { 0L }, log = {})
    repeat(500) { index -> report.add("event $index") }
    val text = report.create("1", "{}")
    assertTrue(text.contains("event 0\n") && text.contains("event 499\n"))
    assertTrue(text.lines().size < 200)
  }
}
