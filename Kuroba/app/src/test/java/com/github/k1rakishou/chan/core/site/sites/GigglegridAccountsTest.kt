package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridAccounts
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridAccountsTest {
  private val server = MockWebServer()
  private var cookies: String? = null
  private val client by lazy {
    GigglegridPostingClient(
      baseUrl = server.url("/"),
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String? = cookies
        override suspend fun save(host: String, cookies: String) {
          this@GigglegridAccountsTest.cookies = cookies
        }
      },
      okHttpClient = { OkHttpClient() },
      modifyRequest = {}
    )
  }
  private val accounts by lazy { GigglegridAccounts { client } }

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun enqueue(body: String, code: Int = 200, setCookie: String? = null) {
    val response = MockResponse().setResponseCode(code).setBody(body)
    setCookie?.let { cookie -> response.addHeader("Set-Cookie", cookie) }
    server.enqueue(response)
  }

  @Test
  fun `log in and log out`() = runBlocking {
    enqueue("""{"account":{"kind":"registered","username":"anon"}}""", setCookie = "session=1; Path=/; HttpOnly")
    enqueue("""{"account":{"kind":"registered","username":"anon","must_change_password":false},"account_request":null}""")
    enqueue("""{"ok":true}""", setCookie = "session=; Path=/; Max-Age=0")
    enqueue("""{"account":null,"account_request":null}""")

    assertEquals("anon", accounts.logIn(" anon ", "pass word")?.username)
    assertNull(accounts.logOut()?.username)

    server.takeRequest().let { request ->
      assertEquals("POST /api/v1/auth/login HTTP/1.1", request.requestLine)
      assertEquals("""{"username":"anon","password":"pass word"}""", request.body.readUtf8())
    }
    server.takeRequest().let { request ->
      assertEquals("/api/v1/auth/me", request.path)
      assertEquals("session=1", request.getHeader("Cookie"))
    }
    assertEquals("POST /api/v1/auth/logout HTTP/1.1", server.takeRequest().requestLine)
    assertNull(server.takeRequest().getHeader("Cookie"))
  }

  @Test
  fun `new accounts wait for approval`() = runBlocking {
    enqueue("""{"status":"pending","request":{"requested_username":"anon","status":"pending"}}""")
    enqueue(
      """{"account":{"kind":"guest","username":null},
        "account_request":{"requested_username":"anon","status":"pending","review_note":""}}"""
    )

    val state = accounts.signUp("anon", "0123456789")
    assertNull(state?.username)
    assertEquals("anon", state?.request?.username)
    assertEquals(true, state?.request?.isPending)
    assertEquals("/api/v1/auth/register", server.takeRequest().path)
  }

  @Test
  fun `the error of the site is shown`() {
    enqueue("""{"error":{"code":"INVALID_CREDENTIALS","message":"Wrong username or password"}}""", code = 401)

    val error = assertThrows(GigglegridPostingClient.ApiException::class.java) {
      runBlocking { accounts.logIn("anon", "wrong") }
    }
    assertEquals("Wrong username or password", error.message)
  }

  @Test
  fun `captcha is requested for logging in`() = runBlocking {
    val required = """{"enabled":true,"required":true,"valid":false}"""
    enqueue(required)
    assertTrue(accounts.isCaptchaRequired(GigglegridAccounts.Action.LogIn))
    assertEquals("/api/v1/block-bypass?scope=login", server.takeRequest().path)

    // The captcha window has to know what it's for
    val notRequired = """{"enabled":true,"required":false,"valid":false}"""
    enqueue(notRequired)
    enqueue(required)
    assertTrue(client.isPassRequired(isNewThread = true))
    assertEquals("/api/v1/block-bypass?scope=post_thread", server.takeRequest().path)
    assertEquals("/api/v1/block-bypass?scope=login", server.takeRequest().path)

    accounts.forgetCaptcha()
    enqueue(notRequired)
    assertFalse(client.isPassRequired(isNewThread = true))
  }

  @Test
  fun `logged in even if the account can't be loaded`() = runBlocking {
    enqueue("""{"account":{"kind":"registered","username":"anon"}}""", setCookie = "session=1")
    enqueue("oops", code = 500)
    assertNull(accounts.logIn("anon", "password"))
    assertEquals("session=1", cookies)
  }

  @Test
  fun `registered users don't need a captcha until the site refuses`() = runBlocking {
    cookies = "session=1"
    val required = """{"enabled":true,"required":true,"valid":false}"""
    enqueue(required)
    enqueue("""{"block_bypass":{"exempt_registered":true,"exempt_registered_auth":false}}""")
    enqueue("""{"account":{"kind":"registered","username":"anon"}}""")
    assertFalse(client.isPassRequired(isNewThread = false))

    client.onPassRefused()
    enqueue(required)
    assertTrue(client.isPassRequired(isNewThread = false))
  }

  @Test
  fun `usernames and passwords`() {
    assertTrue(GigglegridAccounts.isUsernameValid("Anon_1-2"))
    assertFalse(GigglegridAccounts.isUsernameValid("an"))
    assertFalse(GigglegridAccounts.isUsernameValid("an on"))
    assertTrue(GigglegridAccounts.isNewPasswordValid("0123456789"))
    assertFalse(GigglegridAccounts.isNewPasswordValid("012345678"))
  }
}
