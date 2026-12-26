package com.github.k1rakishou.chan.core.site.sites

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridMahjong
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridOwnVotes
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridMahjongTest {
  private val server = MockWebServer()
  private val post = PostDescriptor.create(ChanDescriptor.ThreadDescriptor.create(BoardDescriptor.create("Chud.win", "chud"), 100L), 105L)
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

  private fun state(riichi: Boolean = false, actions: String = """{"can_discard":true,"riichi_discards":[5]}"""): String {
    val you = """{"kind":"human","handle":"You","score":25000,"is_riichi":$riichi,"hand_count":3,"hand":[4,5,999],"drawn_tile":16,
      "discards":[{"tile":1,"was_called":true},{"tile":2,"is_riichi":true}],"melds":[{"kind":"pon","tiles":[8,9,10]}]}"""
    val bot = """{"kind":"bot","handle":"Bot","hand":null,"hand_count":13}"""
    return """{"game":{"title":"T","viewer_seat":0,"red_fives":true},"phase":"turn","turn_seat":0,"wall_remaining":50,"players":[$you,$bot,$bot,$bot],
      "last_discard":{"seat":1,"tile":7},"available_actions":$actions,"turn_deadline_ms":20000,"server_now_ms":5000}""".replace("\n", "")
  }

  private fun parse(json: String): GigglegridMahjong? = GigglegridMahjong.parse(GigglegridPostingClient.parseJsonObject(json))

  @Test
  fun `state of the table`() {
    val table = parse(state())!!
    assertEquals(listOf(4, 5), table.viewer!!.hand)
    assertEquals(listOf(GigglegridMahjong.Discard(2, isRiichi = true)), table.viewer!!.discards)
    assertEquals(listOf(listOf(8, 9, 10)), table.viewer!!.melds)
    assertEquals(15_000L, table.timeLeftMs)
    assertEquals(7, table.lastDiscard)
    assertTrue(table.hasBots)

    listOf("{}", """{"game":{},"phase":"turn","players":[]}""", """{"game":{},"phase":"new","players":[{},{},{},{}]}""").forEach { json ->
      assertNull(json, parse(json))
    }
    assertEquals(4, parse("""{"game":{},"phase":"lobby","players":[{},{},{},{}]}""")!!.players.size)
  }

  @Test
  fun `tiles that can be discarded`() {
    val table = parse(state())!!
    assertTrue(table.canDiscard(4, riichi = false))
    assertTrue(table.canDiscard(16, riichi = false))
    assertTrue(table.canDiscard(5, riichi = true))
    assertFalse(table.canDiscard(4, riichi = true))
    assertFalse(table.canDiscard(20, riichi = false))

    val afterRiichi = parse(state(riichi = true))!!
    assertFalse(afterRiichi.canDiscard(4, riichi = false))
    assertTrue(afterRiichi.canDiscard(16, riichi = false))
    assertFalse(parse(state(actions = "null"))!!.canDiscard(4, riichi = false))
  }

  @Test
  fun `what can be called`() {
    val actions = parse(
      state(
        actions = """{"can_pass":true,"pon_options":[[1,2],[1],"x"],"chi_options":[[4,8]],
          "kan_options":[{"kind":"ankan","tile_type":3},{"kind":"bad","tile_type":3},{"kind":"ankan","tile_type":99}]}"""
      )
    )!!.actions
    assertEquals(listOf(listOf(1, 2)), actions.ponOptions)
    assertEquals(listOf(listOf(4, 8)), actions.chiOptions)
    assertEquals(listOf(GigglegridMahjong.Kan("ankan", 3)), actions.kanOptions)
  }

  @Test
  fun `requests of the moves`() = runBlocking {
    val moves = listOf(
      GigglegridMahjong.Move.Discard(4, riichi = false) to """{"type":"discard","tile":4}""",
      GigglegridMahjong.Move.Discard(5, riichi = true) to """{"type":"discard","tile":5,"riichi":true}""",
      GigglegridMahjong.Move.Chi(listOf(4, 8)) to """{"type":"chi","tiles":[4,8]}""",
      GigglegridMahjong.Move.DeclareKan(GigglegridMahjong.Kan("ankan", 3)) to """{"type":"kan","kind":"ankan","tile_type":3}""",
      GigglegridMahjong.Move.Pass to """{"type":"pass"}"""
    )

    moves.forEach { (move, body) ->
      server.enqueue(MockResponse().setBody("""{"state":${state()}}"""))
      features.moveMahjong(post, move)

      val request = server.takeRequest()
      assertEquals("/api/v1/boards/chud/posts/105/game/action", request.path)
      assertEquals(body, request.body.readUtf8())
    }
  }

  @Test
  fun `changes of the table`() = runBlocking {
    server.enqueue(
      MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody("event: hello\ndata: {}\n\nevent: state\ndata: ${state()}\n\n")
    )

    assertEquals("T", features.mahjongEvents(post).first().title)
    val request = server.takeRequest()
    assertEquals("/api/v1/boards/chud/posts/105/game/events", request.path)
    assertEquals("pass=secret", request.getHeader("Cookie"))
  }
}
