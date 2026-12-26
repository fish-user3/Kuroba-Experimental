package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers the votes of the user because the site only sends the score of a post. A vote is a part of a reply, so there
 * is no way to know what happened to it later.
 * */
class GigglegridOwnVotes(
  private val load: suspend (String) -> String?,
  private val save: suspend (String, String) -> Unit
) {
  private val votes = ConcurrentHashMap<String, Map<Long, Boolean>>()
  private val mutex = Mutex()

  suspend fun load(boardCode: String): Map<Long, Boolean> {
    votes[boardCode]?.let { loaded -> return loaded }

    return mutex.withLock { loadLocked(boardCode) }
  }

  /**
   * @return true for +1, false for -1, null if there is no vote or [load] was not called yet
   * */
  fun loadedVote(postDescriptor: PostDescriptor): Boolean? {
    return votes[postDescriptor.boardDescriptor().boardCode]?.get(postDescriptor.postNo)
  }

  /**
   * @return posts that the user has voted for in the [comment]
   * */
  suspend fun onPosted(chanDescriptor: ChanDescriptor, comment: String): Set<Long> {
    val newVotes = parseComment(comment)
    if (newVotes.isEmpty()) {
      return emptySet()
    }

    val boardCode = chanDescriptor.boardCode()
    mutex.withLock {
      // The newest ones are at the end
      val allVotes = (loadLocked(boardCode) - newVotes.keys + newVotes).toList().takeLast(MAX_VOTES).toMap()
      votes[boardCode] = allVotes
      save(boardCode, encode(allVotes))
    }

    return newVotes.keys
  }

  private suspend fun loadLocked(boardCode: String): Map<Long, Boolean> {
    return votes[boardCode]
      ?: decode(load.invoke(boardCode).orEmpty()).also { loaded -> votes[boardCode] = loaded }
  }

  companion object {
    private const val MAX_VOTES = 1000
    private val QUOTE_REGEX = Regex(">>(\\d{1,18})")

    /**
     * A vote is a line with "+1" or "-1" right after a line with a quote
     * */
    internal fun parseComment(comment: String): Map<Long, Boolean> {
      val lines = comment.lines().map { line -> line.trim() }

      return lines.zipWithNext().mapNotNull { (quote, vote) ->
        val postNo = QUOTE_REGEX.matchEntire(quote)?.groupValues?.get(1)?.toLongOrNull()
        if (postNo == null || (vote != "+1" && vote != "-1")) {
          return@mapNotNull null
        }

        return@mapNotNull postNo to (vote == "+1")
      }.toMap()
    }

    internal fun encode(votes: Map<Long, Boolean>): String {
      return votes.entries.joinToString(separator = " ") { (postNo, up) -> if (up) "+$postNo" else "-$postNo" }
    }

    internal fun decode(votes: String): Map<Long, Boolean> {
      return votes.split(' ')
        .mapNotNull { vote -> vote.drop(1).toLongOrNull()?.let { postNo -> postNo to vote.startsWith('+') } }
        .toMap()
    }
  }
}
