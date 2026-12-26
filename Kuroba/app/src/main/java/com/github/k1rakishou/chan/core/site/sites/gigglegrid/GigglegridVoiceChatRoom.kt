package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.array
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.google.gson.JsonObject
import okhttp3.HttpUrl

data class GigglegridVoiceChatRoom(
  val title: String,
  val pushToTalk: Boolean,
  val isLocked: Boolean,
  val maxParticipants: Long,
  val participants: List<Participant>
) {
  data class Participant(
    val peerId: String,
    val handle: String,
    val isHost: Boolean,
    val isListener: Boolean,
    val isMuted: Boolean,
    val isServerMuted: Boolean,
    val isSpeaking: Boolean
  )

  /**
   * Gives access to the room for a short time. [url] has the secret ticket in it.
   * */
  data class Ticket(val url: HttpUrl, val peerId: String, val isHost: Boolean, val room: GigglegridVoiceChatRoom) {
    companion object {
      fun parse(json: JsonObject, siteUrl: HttpUrl): Ticket? {
        val url = json.string("ws_path")
          // Not "//other.host"
          ?.takeIf { path -> path.startsWith('/') && !path.startsWith("//") && !path.contains('\\') }
          ?.let { path -> siteUrl.resolve(path) }
          ?.takeIf { url -> url.host == siteUrl.host && url.port == siteUrl.port && url.scheme == siteUrl.scheme }
          ?: return null

        return Ticket(
          url = url,
          peerId = json.string("peer_id")?.takeIf { id -> PEER_ID_REGEX.matches(id) } ?: return null,
          isHost = json.boolean("is_host"),
          room = GigglegridVoiceChatRoom.parse(json.obj("vc")) ?: return null
        )
      }
    }
  }

  /**
   * What the host can do.
   * */
  sealed class Moderation(val action: String) {
    data class Mute(val peerId: String, val muted: Boolean) : Moderation(if (muted) "mute" else "unmute")
    data class ForceListening(val peerId: String) : Moderation("force_listen")
    data class Kick(val peerId: String) : Moderation("kick")
    data class Lock(val locked: Boolean) : Moderation(if (locked) "lock" else "unlock")
    data class SetPushToTalk(val enabled: Boolean) : Moderation("set_talk_mode")
    data object End : Moderation("end")

    fun toJson(): JsonObject {
      val json = JsonObject()
      json.addProperty("action", action)

      when (this) {
        is Mute -> json.addProperty("peer_id", peerId)
        is ForceListening -> json.addProperty("peer_id", peerId)
        is Kick -> json.addProperty("peer_id", peerId)
        is SetPushToTalk -> json.addProperty("talk_mode", if (enabled) "ptt" else "open")
        is Lock,
        End -> Unit
      }

      return json
    }
  }

  companion object {
    private const val MAX_PARTICIPANTS = 200
    private val PEER_ID_REGEX = Regex("[A-Za-z0-9_-]{1,64}")

    fun parse(json: JsonObject?): GigglegridVoiceChatRoom? {
      if (json == null) {
        return null
      }

      return GigglegridVoiceChatRoom(
        title = json.string("title").orEmpty().singleLine(80),
        pushToTalk = json.string("talk_mode") == "ptt",
        isLocked = json.boolean("is_locked"),
        maxParticipants = json.long("max_participants").coerceAtLeast(0),
        participants = json.array("participants").take(MAX_PARTICIPANTS).mapNotNull { participant ->
          val peerId = participant.string("peer_id")?.takeIf { id -> PEER_ID_REGEX.matches(id) }
            ?: return@mapNotNull null

          return@mapNotNull Participant(
            peerId = peerId,
            handle = participant.string("handle").orEmpty().singleLine(64).ifEmpty { "?" },
            isHost = participant.boolean("is_host"),
            isListener = participant.boolean("is_listener"),
            isMuted = participant.boolean("is_muted"),
            isServerMuted = participant.boolean("is_server_muted"),
            isSpeaking = participant.boolean("is_speaking")
          )
        }.distinctBy { participant -> participant.peerId }
      )
    }
  }
}
