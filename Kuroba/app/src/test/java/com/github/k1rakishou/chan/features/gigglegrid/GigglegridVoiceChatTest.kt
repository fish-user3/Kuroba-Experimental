package com.github.k1rakishou.chan.features.gigglegrid

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridOwnVotes
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridVoiceChatRoom
import com.github.k1rakishou.chan.features.gigglegrid.voicechat.VoiceChatCodec
import com.github.k1rakishou.chan.features.gigglegrid.voicechat.VoiceChatConnection
import com.github.k1rakishou.chan.features.gigglegrid.voicechat.VoiceChatMixer
import com.github.k1rakishou.chan.features.gigglegrid.voicechat.VoiceChatVoiceGate
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.JsonObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridVoiceChatTest {
  private val server = MockWebServer()
  private val thread = ChanDescriptor.ThreadDescriptor.create(BoardDescriptor.create("Chud.win", "chud"), 100L)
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

  private fun json(text: String): JsonObject = requireNotNull(GigglegridPostingClient.parseJsonObject(text))

  // The site answers with the same frame but with the number of the speaker instead of the version
  private fun toIncoming(packet: ByteArray, slot: Int): ByteArray {
    return byteArrayOf(1, slot.toByte(), (slot shr 8).toByte(), packet[1], packet[2], 0) + packet.drop(4)
  }

  @Test
  fun `encoded packets`() {
    val encoder = VoiceChatCodec.Encoder()
    val samples = ShortArray(VoiceChatCodec.FRAME_SAMPLES) { index -> if (index == 0) 0 else 100 }

    // Calculated by hand: the step index is 0, 8, 16 and so on, every difference is bigger than the step
    val first = encoder.encode(samples)
    assertEquals(248, first.size)
    assertArrayEquals(byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0, 0x70, 0x77), first.copyOf(10))

    val second = encoder.encode(ShortArray(VoiceChatCodec.FRAME_SAMPLES) { -2 })
    assertArrayEquals(byteArrayOf(1, 1, 0, 0, 0xFE.toByte(), 0xFF.toByte()), second.copyOf(6))

    repeat(65_534) { encoder.encode(samples) }
    assertArrayEquals(byteArrayOf(1, 0, 0), encoder.encode(samples).copyOf(3))
  }

  @Test
  fun `sound stays the same after decoding`() {
    val encoder = VoiceChatCodec.Encoder()
    val frames = List(5) { frame ->
      ShortArray(VoiceChatCodec.FRAME_SAMPLES) { index ->
        val time = (frame * VoiceChatCodec.FRAME_SAMPLES + index) / VoiceChatCodec.SAMPLE_RATE.toDouble()
        return@ShortArray (sin(2 * PI * 440 * time) * 10_000).toInt().toShort()
      }
    }

    frames.forEachIndexed { index, samples ->
      val decoded = VoiceChatCodec.decode(toIncoming(encoder.encode(samples), slot = 300))!!
      assertEquals(300, decoded.slot)
      if (index > 0) {
        assertTrue(samples.indices.all { sample -> abs(samples[sample] - decoded.samples[sample]) < 600 })
      }
    }
  }

  @Test
  fun `bad packets are ignored`() {
    val packet = toIncoming(VoiceChatCodec.Encoder().encode(ShortArray(VoiceChatCodec.FRAME_SAMPLES)), slot = 1)
    assertNull(VoiceChatCodec.decode(ByteArray(0)))
    assertNull(VoiceChatCodec.decode(packet.copyOf(packet.size - 1)))
    assertNull(VoiceChatCodec.decode(packet.copyOf().also { it[0] = 2 }))
    // The step index doesn't exist
    assertEquals(VoiceChatCodec.FRAME_SAMPLES, VoiceChatCodec.decode(ByteArray(250) { -1 }.also { it[0] = 1 })!!.samples.size)
  }

  @Test
  fun `voices are mixed`() {
    val mixer = VoiceChatMixer()
    fun frame(slot: Int, value: Int) = VoiceChatCodec.IncomingFrame(slot, ShortArray(VoiceChatCodec.FRAME_SAMPLES) { value.toShort() })

    assertEquals(0, mixer.next()[0].toInt())
    mixer.add(frame(1, 100))
    // Waits for more of them
    assertEquals(0, mixer.next()[0].toInt())
    mixer.add(frame(1, 200))
    repeat(2) { mixer.add(frame(2, 30_000)) }
    assertEquals(30_100, mixer.next()[0].toInt())
    mixer.add(frame(1, 30_000))
    assertEquals(30_200, mixer.next()[0].toInt())
    assertEquals(30_000, mixer.next()[0].toInt())
    assertEquals(0, mixer.next()[0].toInt())

    // Everything old is skipped
    repeat(15) { index -> mixer.add(frame(1, index)) }
    assertEquals(13, mixer.next()[0].toInt())

    // The last frame of a sound is not lost
    repeat(5) { mixer.next() }
    mixer.add(frame(3, 7))
    assertTrue(List(5) { mixer.next()[0].toInt() }.contains(7))
  }

  @Test
  fun `silence is not sent`() {
    val gate = VoiceChatVoiceGate()
    val silence = ShortArray(VoiceChatCodec.FRAME_SAMPLES) { 100 }
    val voice = ShortArray(VoiceChatCodec.FRAME_SAMPLES) { 5_000 }

    assertFalse(gate.isVoice(silence))
    assertTrue(gate.isVoice(voice))
    assertEquals(14, List(20) { gate.isVoice(silence) }.count { it })
  }

  @Test
  fun `the ticket only leads to the site`() {
    val site = "https://chud.win".toHttpUrl()
    fun url(path: String) = GigglegridVoiceChatRoom.Ticket.parse(json("""{"ws_path":"$path","peer_id":"p-1","vc":{}}"""), site)?.url

    assertEquals("https://chud.win/api/v1/vc/ws?ticket=1".toHttpUrl(), url("/api/v1/vc/ws?ticket=1"))
    listOf("", "//evil.example/x", "https://evil.example/", "/\\\\evil.example", "x").forEach { path -> assertNull(path, url(path)) }
    assertNull(GigglegridVoiceChatRoom.Ticket.parse(json("""{"ws_path":"/x"}"""), site))
  }

  @Test
  fun `events of a voice chat`() {
    val room = """{"title":"T","talk_mode":"ptt","is_locked":true,"max_participants":8,"participants":[
      {"peer_id":"a","handle":"A\nB","is_host":true,"is_speaking":true},{"peer_id":"<b>"},{"peer_id":"a"},null,1]}"""

    val event = VoiceChatConnection.parseEvent("""{"type":"welcome","vc":$room}""") as VoiceChatConnection.Event.RoomChanged
    assertTrue(event.room.pushToTalk && event.room.isLocked)
    assertEquals(listOf("A B"), event.room.participants.map { participant -> participant.handle })

    assertEquals(
      VoiceChatConnection.Event.Speaking("a", true),
      VoiceChatConnection.parseEvent("""{"type":"speaking","peer_id":"a","is_speaking":true}""")
    )
    assertEquals(VoiceChatConnection.Event.Ended("x"), VoiceChatConnection.parseEvent("""{"type":"ended","reason":"x"}"""))
    assertEquals(VoiceChatConnection.Event.ForcedToListen, VoiceChatConnection.parseEvent("""{"type":"forced_listen_only"}"""))
    listOf("", "[]", "{}", """{"type":"state"}""", """{"type":"new"}""").forEach { text ->
      assertNull(text, VoiceChatConnection.parseEvent(text))
    }
  }

  @Test
  fun `joining and talking`() = runBlocking {
    val received = LinkedBlockingQueue<Any>()
    server.enqueue(MockResponse().setBody("""{"ws_path":"/api/v1/vc/ws?ticket=t","peer_id":"a","is_host":true,"vc":{"title":"T"}}"""))
    server.enqueue(
      MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          webSocket.send("""{"type":"server_muted","muted":true}""")
          webSocket.send(toIncoming(VoiceChatCodec.Encoder().encode(ShortArray(VoiceChatCodec.FRAME_SAMPLES)), 5).toByteString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
          received += text
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
          received += bytes
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
          received += code
          webSocket.close(code, null)
        }
      })
    )

    val ticket = features.joinVoiceChat(thread)
    assertTrue(ticket.isHost)
    server.takeRequest().let { request ->
      assertEquals("/api/v1/boards/chud/threads/100/vc/join", request.path)
      assertEquals("""{"listen_only":true,"stealth":false}""", request.body.readUtf8())
    }

    val frames = LinkedBlockingQueue<VoiceChatCodec.IncomingFrame>()
    val connection = VoiceChatConnection(onFrame = { frame -> frames += frame })
    connection.open(features, ticket)
    withTimeout(10_000) {
      assertEquals(VoiceChatConnection.Event.Opened, connection.events.first())
      assertEquals(VoiceChatConnection.Event.MutedByServer(true), connection.events.first())
    }
    assertEquals(5, frames.poll(10, TimeUnit.SECONDS)?.slot)
    server.takeRequest().let { request ->
      assertEquals("/api/v1/vc/ws?ticket=t", request.path)
      assertTrue(request.getHeader("Origin") != null)
    }

    connection.setListenOnly(false)
    connection.setMuted(false)
    connection.sendVoice(ShortArray(VoiceChatCodec.FRAME_SAMPLES))
    connection.close()
    assertEquals("""{"type":"listen_only","listen_only":false}""", received.poll(10, TimeUnit.SECONDS))
    assertEquals("""{"type":"mute","muted":false}""", received.poll(10, TimeUnit.SECONDS))
    assertEquals(248, (received.poll(10, TimeUnit.SECONDS) as ByteString).size)
    assertEquals(1000, received.poll(10, TimeUnit.SECONDS))
  }

  @Test
  fun `requests of the host`() {
    fun text(moderation: GigglegridVoiceChatRoom.Moderation) = moderation.toJson().toString()

    assertEquals("""{"action":"unmute","peer_id":"a"}""", text(GigglegridVoiceChatRoom.Moderation.Mute("a", muted = false)))
    assertEquals("""{"action":"kick","peer_id":"a"}""", text(GigglegridVoiceChatRoom.Moderation.Kick("a")))
    assertEquals("""{"action":"set_talk_mode","talk_mode":"ptt"}""", text(GigglegridVoiceChatRoom.Moderation.SetPushToTalk(true)))
    assertEquals("""{"action":"end"}""", text(GigglegridVoiceChatRoom.Moderation.End))
  }
}
