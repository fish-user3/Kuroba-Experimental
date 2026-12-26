package com.github.k1rakishou.chan.features.gigglegrid

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPlayer
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.features.gigglegrid.player.PlayerClock
import com.github.k1rakishou.chan.features.gigglegrid.player.YoutubeEmbed
import com.github.k1rakishou.chan.features.gigglegrid.player.YoutubePlayerView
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
class GigglegridSharedPlayerTest {
  private fun player(playing: Boolean, position: Int = 30, items: Boolean = true): GigglegridPlayer {
    val videos = if (items) """[{"id":"1","youtube_id":"abcdefghijk","duration_sec":100}]""" else "[]"
    val json = """{"current_item_id":"1","is_playing":$playing,"started_at":null,"paused_position_sec":$position,"items":$videos}"""
    return GigglegridPlayer.parse(GigglegridPostingClient.parseJsonObject(json))!!
  }

  private fun state(playerState: Int, position: Double, videoId: String? = "abcdefghijk", errorCode: Int? = null): YoutubeEmbed.State {
    return YoutubeEmbed.State(videoId, errorCode, playerState, position, durationSec = 100.0)
  }

  @Test
  fun `the player follows the site`() {
    fun script(player: GigglegridPlayer, state: YoutubeEmbed.State) = YoutubeEmbed.syncScript(player, state, serverNow = 0L)

    assertEquals("load('abcdefghijk', 30.00, true)", script(player(playing = true), state(5, 0.0, videoId = null)))
    assertNull(script(player(playing = true), state(1, 31.0)))
    assertEquals("command('seekTo', 30.00)", script(player(playing = true), state(1, 32.0)))
    assertEquals("command('playVideo')", script(player(playing = true), state(2, 30.0)))
    assertEquals("command('seekTo', 30.00);command('pauseVideo')", script(player(playing = false), state(3, 0.0)))
    assertNull(script(player(playing = true), state(-1, 0.0, errorCode = 150)))
    assertNull(script(player(playing = true, position = 100), state(0, 100.0)))
    assertEquals("command('pauseVideo')", script(player(playing = true, items = false), state(1, 5.0)))
  }

  @Test
  fun `state of the page`() {
    val state = YoutubeEmbed.State.parse(
      """"{\"video\":\"abcdefghijk\",\"error\":null,\"state\":1,\"position\":1.5,\"duration\":60}""""
    )!!
    assertEquals("abcdefghijk", state.videoId)
    assertTrue(state.isPlaying)
    assertFalse(state.hasEnded)
    assertEquals(1.5, state.positionSec, 0.0)
    listOf(null, "null", "", "{}", "\"x\"", "undefined").forEach { result -> assertNull(result, YoutubeEmbed.State.parse(result)) }
  }

  @Test
  fun `only scripts of youtube can be loaded`() {
    val page = YoutubeEmbed.page("nonce1")
    assertTrue(page.contains("default-src 'none'"))
    assertEquals(listOf("https://www.youtube.com/iframe_api"), Regex("src=\"([^\"]+)\"").findAll(page).map { it.groupValues[1] }.toList())

    assertTrue(YoutubePlayerView.isYoutubeUrl("https", "www.youtube.com"))
    assertFalse(YoutubePlayerView.isYoutubeUrl("http", "www.youtube.com"))
    assertFalse(YoutubePlayerView.isYoutubeUrl("https", "www.youtube.com.evil.example"))
    assertFalse(YoutubePlayerView.isYoutubeUrl("intent", "www.youtube.com"))
  }

  @Test
  fun `clock of the site`() {
    var now = 0L
    val clock = PlayerClock { now }
    clock.onServerTime(serverNow = 1_050, requestedAt = 0, receivedAt = 100)
    assertEquals(1_000L, clock.now())

    // Small differences are because of the network
    clock.onServerTime(serverNow = 2_050, requestedAt = 0, receivedAt = 100)
    assertEquals(1_350L, clock.now())

    now = 5_000L
    clock.onServerTime(serverNow = 100_000, requestedAt = 5_000, receivedAt = 5_000)
    assertEquals(100_000L, clock.now())
  }
}
