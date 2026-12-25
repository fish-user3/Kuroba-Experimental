package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPow
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridReplyCall
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.InlineEmote
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaPages
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.runBlocking
import com.github.k1rakishou.chan.utils.containsPattern
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridPostingTest {
  private val server = MockWebServer()
  private val cookies = mutableMapOf<String, String>()
  private val client by lazy {
    GigglegridPostingClient(
      baseUrl = server.url("/"),
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String? = cookies[host]
        override suspend fun save(host: String, cookies: String) {
          this@GigglegridPostingTest.cookies[host] = cookies
        }
      },
      okHttpClient = { OkHttpClient() },
      modifyRequest = {}
    )
  }

  private val board = BoardDescriptor.create("Chud.win", "chud")
  private val thread = ChanDescriptor.ThreadDescriptor.create(board, 100L)
  private val catalog = ChanDescriptor.CatalogDescriptor.create(board)

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun enqueue(body: String, code: Int = 200, vararg setCookies: String) {
    val response = MockResponse().setResponseCode(code).setBody(body)
    setCookies.forEach { cookie -> response.addHeader("Set-Cookie", cookie) }
    server.enqueue(response)
  }

  // Expected values were calculated with argon2-cffi (the reference C implementation)
  @Test
  fun `proof of work matches the reference implementation`() = runBlocking {
    assertEquals(listOf("15", "24", "0"), GigglegridPow.solve("test-seed", GigglegridPow.Params(1024, 1, 3, 4)))
    assertEquals(listOf("9"), GigglegridPow.solve("test-seed", GigglegridPow.Params(16384, 1, 1, 4)))
  }

  @Test
  fun `absurd proof of work is rejected`() {
    listOf(
      GigglegridPow.Params(Int.MAX_VALUE, 1, 8, 4),
      GigglegridPow.Params(16384, 1000, 8, 4),
      GigglegridPow.Params(16384, 1, 1000, 4),
      GigglegridPow.Params(16384, 1, 8, 32)
    ).forEach { params ->
      assertThrows(IOException::class.java) { runBlocking { GigglegridPow.solve("seed", params) } }
    }
  }

  @Test
  fun `the whole flow of getting a pass`() = runBlocking {
    enqueue("""{"enabled":true,"required":true,"valid":false,"reason":"missing"}""")
    enqueue("""{"block_bypass":{"captcha_provider":"hcaptcha","captcha_site_key":"76962526-8b92"}}""")
    enqueue(
      body = """{"challenge":"c","seed":"test-seed","pow":{"memory_kib":1024,"iterations":1,"sub_proofs":3,"bits":4}}"""
    )
    enqueue("""{"valid":true}""", 200, "pass=secret; Path=/; HttpOnly", "cf_clearance=1; Path=/")
    enqueue("""{"token":"post-token"}""")

    assertTrue(client.isPassRequired(isNewThread = false))
    assertEquals(CaptchaWidget(CaptchaWidget.Provider.HCaptcha, "76962526-8b92"), client.captchaWidget())
    val challenge = client.startChallenge("captcha")
    client.finishChallenge(challenge, GigglegridPow.solve(challenge.seed, challenge.powParams))
    assertEquals("post-token", client.postToken())

    assertEquals("/api/v1/block-bypass?scope=post_reply", server.takeRequest().path)
    assertEquals("/api/v1/site-config", server.takeRequest().path)
    server.takeRequest().let { request ->
      assertEquals("/api/v1/block-bypass/captcha", request.path)
      assertEquals("""{"captcha_token":"captcha"}""", request.body.readUtf8())
      assertEquals("http://${server.hostName}:${server.port}", request.getHeader("Origin"))
    }
    server.takeRequest().let { request ->
      assertEquals("/api/v1/block-bypass", request.path)
      assertEquals("""{"challenge":"c","solutions":["15","24","0"]}""", request.body.readUtf8())
      assertNull(request.getHeader("Cookie"))
    }
    assertEquals("pass=secret", server.takeRequest().getHeader("Cookie"))
  }

  @Test
  fun `cookies can be removed by the server`() = runBlocking {
    enqueue("""{"token":"1"}""", 200, "a=1", "b=2")
    enqueue("""{"token":"1"}""", 200, "a=; Max-Age=0")
    repeat(2) { client.postToken() }

    assertEquals(mapOf(server.hostName to "b=2"), cookies)
  }

  @Test
  fun `bad cookies are ignored`() = runBlocking {
    enqueue("""{"token":"1"}""", 200, "a=1", "b=2")
    enqueue("""{"token":"1"}""", 200, "a=deleted; path=/; max-age=0", "bad name=1", "c=1 2", "d=${"1".repeat(5000)}")
    repeat(2) { client.postToken() }

    assertEquals(mapOf(server.hostName to "b=2"), cookies)
  }

  @Test
  fun `proof-of-work has a time limit`() {
    assertThrows(IOException::class.java) {
      runBlocking { GigglegridPow.solve("test-seed", GigglegridPow.Params(16384, 8, 32, 12), maxTimeMs = 200) }
    }
  }

  @Test
  fun `pattern that is cut off at the end`() {
    assertFalse("<title>Just".toByteArray().containsPattern(0, "Just a".toByteArray()))
    assertTrue("<title>Just a".toByteArray().containsPattern(0, "Just a".toByteArray()))
  }

  @Test
  fun `redirects are not followed`() {
    server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/other"))
    assertThrows(IOException::class.java) { runBlocking { client.postToken() } }
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `bad captcha config is rejected`() {
    enqueue("""{"block_bypass":{"captcha_provider":"hcaptcha","captcha_site_key":"'});alert(1);//"}}""")
    enqueue("""{"block_bypass":{"captcha_provider":"evil","captcha_site_key":"1"}}""")
    enqueue("""{}""")

    repeat(3) { assertThrows(Exception::class.java) { runBlocking { client.captchaWidget() } } }
  }

  @Test
  fun `captcha page only allows scripts of the captcha provider`() {
    val page = CaptchaPages.widget(CaptchaWidget(CaptchaWidget.Provider.HCaptcha, "key"), true, "nonce1")

    assertTrue(page.contains("default-src 'none'; script-src 'nonce-nonce1' https://hcaptcha.com https://*.hcaptcha.com;"))
    assertTrue(page.contains("sitekey: 'key'"))
    assertFalse(page.contains("cloudflare"))
  }

  @Test
  fun `reply responses`() {
    parse(201, """{"thread_no":100,"pending_approval":false,"post":{"post_no":105}}""", thread).let { response ->
      assertTrue(response.posted)
      assertFalse(response.pendingApproval)
      assertEquals(100L, response.threadNo)
      assertEquals(105L, response.postNo)
    }
    val pending = """{"thread_no":null,"thread_pending_no":5,"pending_approval":true,"post":{"post_no":null}}"""
    parse(201, pending, catalog).let { response ->
      assertTrue(response.posted)
      assertTrue(response.pendingApproval)
      assertEquals(0L, response.threadNo)
      assertNull(response.postDescriptorOrNull)
    }
    assertEquals(100L, parse(201, pending, thread).threadNo)
    parse(403, """{"error":{"code":"BLOCK_BYPASS_REQUIRED","message":"Verify"}}""", thread).let { response ->
      assertFalse(response.posted)
      assertTrue(response.requireAuthentication)
      assertEquals("Verify", response.errorMessage)
    }
    assertEquals(
      ReplyResponse.BanInfo.Banned,
      parse(403, """{"error":{"code":"BANNED","message":"Bye"}}""", thread).banInfo
    )
    parse(502, "<html>", thread).let { response ->
      assertFalse(response.posted)
      assertEquals("Bad response from the site (502)", response.errorMessage)
    }
  }

  private fun parse(code: Int, body: String, descriptor: ChanDescriptor): ReplyResponse {
    val replyResponse = ReplyResponse()
    replyResponse.siteDescriptor = board.siteDescriptor
    replyResponse.boardCode = board.boardCode
    GigglegridReplyCall.parseReplyResponse(code, body, descriptor, replyResponse)
    return replyResponse
  }

  @Test
  fun `only emotes hosted by the site are loaded`() {
    val site = "https://chud.win".toHttpUrl()
    val id = "a".repeat(64)
    fun emote(src: String) = InlineEmote.parse("""hi <img class="emote" src="$src" alt="[laugh]" title="x">""", site)

    assertEquals(listOf(InlineEmote("[laugh]", "https://chud.win/emote/$id".toHttpUrl())), emote("/emote/$id"))
    assertTrue(emote("https://evil.example/emote/$id").isEmpty())
    assertTrue(emote("//evil.example/emote/$id").isEmpty())
    assertTrue(emote("/emote/../api/v1/logout").isEmpty())
    assertTrue(emote("/emote/$id?x=1").isEmpty())
    assertTrue(InlineEmote.parse(null, site).isEmpty())
  }

  @Test
  fun `boundary has the format of WebView`() {
    assertTrue(GigglegridReplyCall.createBoundary().matches(Regex("----WebKitFormBoundary[A-Za-z0-9]{16}")))
  }
}
