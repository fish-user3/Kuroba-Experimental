package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.archive.NativeArchivePost
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridOwnVotes
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridSearch
import com.github.k1rakishou.chan.core.site.sites.search.GigglegridSearchParams
import com.github.k1rakishou.chan.core.site.sites.search.PageCursor
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridSearchTest {
  private val server = MockWebServer()
  private val site = SiteDescriptor.create("Chud.win")
  private val features by lazy {
    val client = GigglegridPostingClient(
      baseUrl = server.url("/"),
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String = "pass=secret"
        override suspend fun save(host: String, cookies: String) = Unit
      },
      okHttpClient = { OkHttpClient() },
      modifyRequest = {}
    )
    return@lazy GigglegridFeatures({ server.url("/") }, { client }, GigglegridOwnVotes({ null }, { _, _ -> }))
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  private fun nodes(json: String): List<JsonObject> = JsonParser.parseString(json).asJsonArray.map { it.asJsonObject }

  @Test
  fun `pages of the archive`() = runBlocking {
    val threads = """[{"thread_no":5,"subject":"S","raw_excerpt":"a\r\nb"},{"thread_no":5},{"thread_no":4,"raw_excerpt":""},{},null]"""
    server.enqueue(MockResponse().setBody("""{"page":1,"total_pages":2,"threads":$threads}"""))
    server.enqueue(MockResponse().setBody("""{"page":2,"total_pages":2,"threads":[]}"""))

    val board = BoardDescriptor.create(site, "chud")
    val firstPage = features.archive(board, 1)
    assertEquals(
      listOf(NativeArchivePost.GigglegridNativeArchivePost(5, "S \u2014 a b"), NativeArchivePost.GigglegridNativeArchivePost(4, "")),
      firstPage.posts
    )
    assertEquals(2, firstPage.nextPage)
    assertNull(features.archive(board, 2).nextPage)

    val request = server.takeRequest()
    assertEquals("/api/v1/boards/chud/archive?page=1", request.path)
    assertNull(request.getHeader("Cookie"))
  }

  @Test
  fun `search results`() = runBlocking {
    val post = """{"board_slug":"chud","thread_no":10,"post_no":12,"is_op":false,"name":"N","subject":"","created_at":"2026-01-02T03:04:05.000Z",
      "body_ast":[{"type":"text","value":"hi"}],"attachments":[{"thumb_url":"/thumb/a"},{"thumb_url":"https://evil.example/b"},
      {"thumb_url":"/thumb/c","is_spoiler":true}]}"""
    val pending = """{"board_slug":"chud","thread_no":10,"post_no":null}"""
    val badBoard = """{"board_slug":"../x","thread_no":10,"post_no":1}"""
    server.enqueue(MockResponse().setBody("""{"total":60,"page":2,"total_pages":3,"results":[$post,$pending,$badBoard]}"""))

    val result = features.search(GigglegridSearchParams("chud", site, " a&b ", page = 2))
    assertEquals("/api/v1/search?q=a%26b&boards=chud&page=2", server.takeRequest().path)
    assertEquals(PageCursor.Page(3), result.nextPageCursor)
    assertEquals(60, result.totalFoundEntries)

    val foundPost = result.searchEntries.single().posts.single()
    assertEquals(12L, foundPost.postDescriptor.postNo)
    assertEquals(10L, foundPost.postDescriptor.getThreadNo())
    assertEquals(listOf(server.url("/thumb/a")), foundPost.postImageUrlRawList)
    assertEquals(1_767_323_045_000L, foundPost.dateTime.millis)
  }

  @Test
  fun `nothing was found`() = runBlocking {
    server.enqueue(MockResponse().setBody("""{"total":0,"page":1,"total_pages":1,"results":[]}"""))
    val result = features.search(GigglegridSearchParams(null, site, "abc", page = null))
    assertEquals("/api/v1/search?q=abc", server.takeRequest().path)
    assertTrue(result.searchEntries.isEmpty())
    assertEquals(PageCursor.End, result.nextPageCursor)
  }

  @Test
  fun `a pass may be required`() = runBlocking {
    server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":{"code":"BLOCK_BYPASS_REQUIRED","message":"x"}}"""))
    val error = runCatching { features.search(GigglegridSearchParams(null, site, "abc", page = null)) }.exceptionOrNull()
    assertTrue((error as GigglegridPostingClient.ApiException).isPassRequired)
  }

  @Test
  fun `texts of posts`() {
    fun html(json: String) = GigglegridSearch.commentToHtml(nodes(json))

    assertEquals("&lt;b&gt;&amp;<br>", html("""[{"type":"text","value":"<b>&"},{"type":"linebreak"}]"""))
    assertEquals(
      "&gt;&gt;5&gt;&gt;&gt;/b/6",
      html("""[{"type":"quote","post_no":5,"cross_board":false},{"type":"quote","post_no":6,"board":"b","cross_board":true}]""")
    )
    assertEquals("<s><b>a</b></s>", html("""[{"type":"spoiler","children":[{"type":"bold","children":[{"type":"text","value":"a"}]}]}]"""))
    assertEquals("a[b]", html("""[{"type":"new","children":[{"type":"text","value":"a"},{"type":"emote","slug":"b"}]},{}]"""))
    assertEquals("2d6 = 7", html("""[{"type":"dice","expr":"2d6","total":7,"rolls":[3,4]}]"""))

    val deep = """{"type":"redtext","children":[""".repeat(100) + """{"type":"text","value":"a"}""" + "]}".repeat(100)
    assertEquals("", html("[$deep]"))
  }
}
