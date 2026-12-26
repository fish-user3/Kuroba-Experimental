package com.github.k1rakishou.chan.features.gigglegrid.voicechat

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridVoiceChatRoom
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.singleLine
import com.google.gson.JsonObject
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * The connection to a voice chat. Json is used to control it and binary packets have the sound, see [VoiceChatCodec].
 * */
class VoiceChatConnection(private val onFrame: (VoiceChatCodec.IncomingFrame) -> Unit) {
  private val encoder = VoiceChatCodec.Encoder()
  private val _events = Channel<Event>(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private var webSocket: WebSocket? = null

  /**
   * Ends with [Event.Closed]
   * */
  val events: Flow<Event> = _events.receiveAsFlow()

  suspend fun open(features: GigglegridFeatures, ticket: GigglegridVoiceChatRoom.Ticket) {
    webSocket = features.connectToVoiceChat(ticket, Listener())
  }

  fun close() {
    webSocket?.close(NORMAL_CLOSURE, "Leave VC")
    webSocket = null
  }

  fun setListenOnly(listenOnly: Boolean) = send("listen_only") { addProperty("listen_only", listenOnly) }

  fun setMuted(muted: Boolean) = send("mute") { addProperty("muted", muted) }

  private fun send(type: String, addFields: JsonObject.() -> Unit) {
    val json = JsonObject()
    json.addProperty("type", type)
    json.addFields()
    webSocket?.send(json.toString())
  }

  fun sendVoice(samples: ShortArray) {
    val packet = encoder.encode(samples)
    val currentWebSocket = webSocket ?: return

    // Nobody needs an old voice
    if (currentWebSocket.queueSize() < MAX_SEND_QUEUE_SIZE) {
      currentWebSocket.send(packet.toByteString())
    }
  }

  private inner class Listener : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) {
      _events.trySend(Event.Opened)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      if (text.length <= MAX_MESSAGE_SIZE) {
        parseEvent(text)?.let { event -> _events.trySend(event) }
      }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
      if (bytes.size <= MAX_MESSAGE_SIZE) {
        VoiceChatCodec.decode(bytes.toByteArray())?.let { frame -> onFrame(frame) }
      }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
      webSocket.close(NORMAL_CLOSURE, null)
      _events.trySend(Event.Closed(error = null))
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      _events.trySend(Event.Closed(error = t))
    }
  }

  sealed interface Event {
    data object Opened : Event
    data class RoomChanged(val room: GigglegridVoiceChatRoom) : Event
    data class Speaking(val peerId: String, val isSpeaking: Boolean) : Event
    data class PushToTalkChanged(val pushToTalk: Boolean) : Event
    data object ForcedToListen : Event
    data class MutedByServer(val muted: Boolean) : Event
    data class Kicked(val reason: String) : Event
    data class Ended(val reason: String) : Event
    data class Closed(val error: Throwable?) : Event
  }

  companion object {
    private const val NORMAL_CLOSURE = 1000
    private const val MAX_MESSAGE_SIZE = 256 * 1024
    private const val MAX_SEND_QUEUE_SIZE = 16 * 1024
    private const val MAX_REASON_LENGTH = 200

    internal fun parseEvent(text: String): Event? {
      val json = GigglegridPostingClient.parseJsonObject(text)
        ?: return null

      return when (json.string("type")) {
        "welcome",
        "state" -> GigglegridVoiceChatRoom.parse(json.obj("vc"))?.let { room -> Event.RoomChanged(room) }
        "speaking" -> json.string("peer_id")?.let { peerId -> Event.Speaking(peerId, json.boolean("is_speaking")) }
        "talk_mode_changed" -> Event.PushToTalkChanged(json.string("talk_mode") == "ptt")
        "forced_listen_only" -> Event.ForcedToListen
        "server_muted" -> Event.MutedByServer(json.boolean("muted"))
        "kicked" -> Event.Kicked(json.string("reason").orEmpty().singleLine(MAX_REASON_LENGTH))
        "ended" -> Event.Ended(json.string("reason").orEmpty().singleLine(MAX_REASON_LENGTH))
        else -> null
      }
    }
  }
}
