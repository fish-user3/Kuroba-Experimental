package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.common.vichan.VichanFormActions
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPostDraft
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPostForm
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import com.github.k1rakishou.chan.ui.captcha.flow.ImageCaptcha
import com.github.k1rakishou.chan.core.site.common.vichan.VichanSiteReport
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VichanPostFormTest {
  private val pageUrl = "https://soyjak.st/soy/thread/1.html".toHttpUrl()
  private val postUrl = "https://soyjak.st/post.php".toHttpUrl()

  // The same fields as in templates/post_form.html of vichan
  private fun parse(captchaRow: String) = VichanPostForm.parse(
    html = """
      <form name="report"><input name="reason" value="x"></form>
      <form name="post" action="/post.php" method="post">
        <input type="hidden" name="thread" value="1"><input type="hidden" name="board" value="soy">
        <input type="hidden" name="hash" value="abc"><textarea name="antibot" style="display:none">def</textarea>
        <table><tr><td><input type="text" name="name"><input type="checkbox" name="no_country"></td></tr>
        <tr><td><input type="submit" name="post" value="New Reply"><input type="checkbox" name="spoiler"></td></tr>
        <tr><td><textarea name="body"></textarea></td></tr>$captchaRow
        <tr><td><input type="file" name="file"></td></tr>
        <tr><td><input type="checkbox" name="raw"></td></tr></table>
      </form>
    """,
    pageUrl = pageUrl
  )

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
  fun `antispam fields`() {
    val form = parse("")
    assertEquals(mapOf("hash" to "abc", "antibot" to "def", "post" to "New Reply"), form.antispamFields)
    assertEquals(VichanPostForm.Captcha.None, form.captcha)
  }

  @Test
  fun `captcha types`() {
    val text = parse("""<tr class='captcha'><td><script>load_captcha("/inc/captcha/entrypoint.php", "abc");</script></td></tr>""")
    assertEquals(
      VichanPostForm.Captcha.Text("https://soyjak.st/inc/captcha/entrypoint.php?mode=get&extra=abc".toHttpUrl()),
      text.captcha
    )
    assertEquals(
      VichanPostForm.Captcha.Widget(CaptchaWidget(CaptchaWidget.Provider.HCaptcha, "key-1")),
      parse("""<tr><td><div class="h-captcha" data-sitekey="key-1"></div></td></tr>""").captcha
    )
    assertEquals(
      VichanPostForm.Captcha.Unsupported,
      parse("""<tr><td><div id="new-captcha"></div></td></tr>""").captcha
    )
  }

  @Test
  fun `malicious forms are rejected`() {
    listOf(
      """<tr><td><script>load_captcha("https://evil.example/", "abc");</script></td></tr>""",
      """<tr><td><script>load_captcha("//evil.example/", "abc");</script></td></tr>""",
      """<tr><td><div class="h-captcha" data-sitekey="'});alert(1);//"></div></td></tr>"""
    ).forEach { row -> assertThrows(Exception::class.java) { parse(row) } }
  }

  @Test
  fun `captcha parameters`() {
    assertEquals(
      mapOf("captcha_text" to "abc", "captcha_cookie" to "cookie"),
      VichanFormActions.captchaParameters(CaptchaSolution.ChallengeWithSolution("captcha_text", "cookie", "abc"))
    )
    assertEquals(
      mapOf("h-captcha-response" to "token"),
      VichanFormActions.captchaParameters(CaptchaSolution.ChallengeWithSolution("h-captcha-response", "", "token"))
    )
  }

  // The same elements as on soyjak.st
  private fun imageCaptcha(endpoint: String) = parse(
    """<tr class="mccaptcha-container" data-check-required hidden><td>
      <input type="text" name="captcha_text"><input type="hidden" name="x"><input type="hidden" name="y">
      <input type="hidden" name="guid"><script src="/js/load-captcha.js" data-endpoint="$endpoint"></script></td></tr>"""
  )

  @Test
  fun `image captcha of soyjak st`() {
    val form = imageCaptcha("/inc/mccaptcha/entrypoint.php?mode=check")
    val captcha = form.captcha as VichanPostForm.Captcha.Image
    assertEquals("https://soyjak.st/inc/mccaptcha/entrypoint.php?mode=check", captcha.checkUrl.toString())
    assertEquals("https://soyjak.st/inc/mccaptcha/entrypoint.php?mode=captcha", captcha.captchaUrl.toString())
    assertEquals(setOf("hash", "antibot", "post"), form.antispamFields.keys)

    // They get the cookies of the site
    listOf("https://evil.example/", "//evil.example/", "http://soyjak.st/", "https://soyjak.st:8443/")
      .forEach { endpoint -> assertThrows(IOException::class.java) { imageCaptcha(endpoint) } }
  }

  @Test
  fun `parameters of a post`() {
    val form = imageCaptcha("/check")
    val draft = VichanPostDraft(embedUrl = "https://youtu.be/a", threadOptions = setOf("show_ids"))
    val withoutCaptcha = VichanFormActions.postParameters(form, null, draft, isNewThread = false)
    assertEquals("1", withoutCaptcha["json_response"])
    assertEquals("abc", withoutCaptcha["hash"])
    assertEquals("https://youtu.be/a", withoutCaptcha["embed"])
    assertEquals("", withoutCaptcha["guid"])
    assertFalse("show_ids" in withoutCaptcha)

    val solution = VichanFormActions.imageCaptchaSolution("a,b", ImageCaptcha.Answer("text", 3, 4))
    val withCaptcha = VichanFormActions.postParameters(form, solution, draft, isNewThread = true)
    assertEquals(
      mapOf("captcha_text" to "text", "x" to "3", "y" to "4", "guid" to "a,b"),
      withCaptcha.filterKeys { name -> name in setOf("captcha_text", "x", "y", "guid") }
    )
    assertEquals("on", withCaptcha["show_ids"])
  }

  @Test
  fun `cookies of cloudflare are not mixed up`() {
    assertEquals("a=1; b=2=3", VichanFormActions.siteCookies("a=1; cf_clearance=x; __cf_bm=y; b=2=3; broken; c=\u3042"))
    assertEquals("", VichanFormActions.siteCookies(null))
  }

  @Test
  fun `captcha solutions of other sites are not sent`() {
    assertTrue(VichanFormActions.captchaParameters(CaptchaSolution.ChallengeWithSolution("uuid", "a", "b")).isEmpty())
  }

  private fun reply(result: String, url: String = postUrl.toString(), threadNo: Long = 0L): ReplyResponse {
    val replyResponse = ReplyResponse()
    replyResponse.threadNo = threadNo
    VichanFormActions.parseReplyResponse(url.toHttpUrl(), result, replyResponse)
    return replyResponse
  }

  private fun assertPosted(threadNo: Long, postNo: Long, response: ReplyResponse) {
    assertTrue(response.posted)
    assertEquals(threadNo, response.threadNo)
    assertEquals(postNo, response.postNo)
  }

  @Test
  fun `successful replies`() {
    assertPosted(1L, 5L, reply("""{"redirect":"\/soy\/thread\/1.html#5","noko":true,"id":"5"}"""))
    assertPosted(1L, 5L, reply("""{"redirect":"\/soy\/index.html","noko":false,"id":"5"}""", threadNo = 1L))
    assertPosted(6L, 6L, reply("""{"redirect":"\/soy\/index.html","noko":false,"id":6}"""))
    assertPosted(1L, 5L, reply("<html></html>", url = "https://soyjak.st/soy/thread/1.html#5"))
  }

  @Test
  fun `unsuccessful replies`() {
    reply("""{"error":"You seem to have mistyped the verification."}""").let { response ->
      assertFalse(response.posted)
      assertTrue(response.requireAuthentication)
    }
    reply("""{"error":"Flood <b>detected<\/b>"}""").let { response ->
      assertFalse(response.requireAuthentication)
      assertEquals("Flood detected", response.errorMessage)
    }
    reply("<title>Error</title><h1>Error</h1><h2>Thread locked.</h2>", threadNo = 1L).let { response ->
      assertFalse(response.posted)
      assertEquals("Thread locked.", response.errorMessage)
    }
    assertEquals(ReplyResponse.BanInfo.Banned, reply("""{"banned":true}""").banInfo)
    assertFalse(reply("<html>something else</html>", threadNo = 1L).posted)
  }

  @Test
  fun `site report has no private data`() {
    val html = """
      <a href="/soy/index.html" title="soyjaks">soy</a><a href="https://other.example/x/">x</a>
      <form name="post" action="/post.php"><input type="hidden" name="hash" value="secret1">
      <textarea name="body">secret2</textarea><input type="submit" name="post" value="New Reply"></form>
      <div id="new-captcha"><input name="token" value="secret3"></div>
    """
    val report = VichanSiteReport.describeHtml(Jsoup.parse(html, pageUrl.toString()))

    assertFalse(report.contains("secret"))
    assertTrue(report.contains("boards: [soy (soyjaks)]"))
    assertTrue(report.contains("New Reply"))
    assertTrue(report.contains("new-captcha"))
    assertEquals("a [ip] b [ip] 12:30:45", VichanSiteReport.removeIpAddresses("a 1.2.3.4 b 2001:db8:0:1:2:3:4:5 12:30:45"))
  }
}
