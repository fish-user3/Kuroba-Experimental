package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.google.gson.JsonObject

/**
 * What the site sends to everybody who has a thread open.
 * */
sealed interface GigglegridThreadEvent {
  data object Connected : GigglegridThreadEvent

  /**
   * Posts were added, changed or deleted, [extras] are those of the post that was added or changed
   * */
  data class PostsChanged(val postNo: Long?, val extras: GigglegridPostExtras?) : GigglegridThreadEvent

  data class PollUpdated(
    val postNo: Long,
    val counts: List<Long>?,
    val totalVotes: Long,
    val totalVoters: Long,
    val resultsVisible: Boolean,
    val isClosed: Boolean
  ) : GigglegridThreadEvent {

    fun applyTo(poll: GigglegridPoll): GigglegridPoll {
      val visibleCounts = counts.takeIf { resultsVisible || poll.resultsVisible || poll.isCreator }

      return poll.copy(
        options = poll.options.map { option ->
          if (visibleCounts == null) option else option.copy(count = visibleCounts.getOrNull(option.index))
        },
        totalVotes = totalVotes,
        totalVoters = totalVoters,
        resultsVisible = resultsVisible || poll.resultsVisible,
        isClosed = isClosed
      )
    }
  }

  data class VoiceChatUpdated(val postNo: Long, val voiceChat: GigglegridVoiceChat) : GigglegridThreadEvent
  data class GameUpdated(val postNo: Long, val game: GigglegridGame) : GigglegridThreadEvent
  data class PlayerUpdated(val player: GigglegridPlayer) : GigglegridThreadEvent

  companion object {
    private const val MAX_POLL_OPTIONS = 25

    fun parse(json: JsonObject): GigglegridThreadEvent? {
      val changedPostNo = json.long("post_no").takeIf { postNo -> postNo > 0L }

      return when (json.string("type")) {
        "post_created",
        "post_updated" -> {
          val post = json.obj("post") ?: return null
          val postNo = post.long("post_no").takeIf { postNo -> postNo > 0L }
          PostsChanged(postNo, GigglegridPostExtras.parsePost(post, thread = null))
        }
        "post_deleted",
        "thread_updated" -> PostsChanged(postNo = null, extras = null)
        "poll_updated" -> changedPostNo?.let { postNo -> parsePoll(postNo, json) }
        "vc_updated" -> changedPostNo?.let { postNo ->
          GigglegridVoiceChat.parse(json.obj("vc"))?.let { voiceChat -> VoiceChatUpdated(postNo, voiceChat) }
        }
        "game_updated" -> changedPostNo?.let { postNo ->
          GigglegridGame.parse(json.obj("game"))?.let { game -> GameUpdated(postNo, game) }
        }
        "player_updated" -> GigglegridPlayer.parse(json.obj("player"))?.let { PlayerUpdated(it) }
        else -> null
      }
    }

    private fun parsePoll(postNo: Long, json: JsonObject): PollUpdated {
      return PollUpdated(
        postNo = postNo,
        counts = json.get("counts")?.takeIf { element -> element.isJsonArray }?.asJsonArray
          ?.take(MAX_POLL_OPTIONS)
          ?.map { count -> count.takeIf { it.isJsonPrimitive }?.asString?.toLongOrNull()?.coerceAtLeast(0) ?: 0L },
        totalVotes = json.long("total_votes").coerceAtLeast(0),
        totalVoters = json.long("total_voters").coerceAtLeast(0),
        resultsVisible = json.boolean("results_visible"),
        isClosed = json.boolean("is_closed")
      )
    }
  }
}
