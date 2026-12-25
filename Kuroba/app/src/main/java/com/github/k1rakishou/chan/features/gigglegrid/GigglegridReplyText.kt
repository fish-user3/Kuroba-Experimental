package com.github.k1rakishou.chan.features.gigglegrid

/**
 * Inserts things into the text of a reply the same way the site does it.
 * */
internal object GigglegridReplyText {
  private const val NO_SPACE_AFTER = "([{\"'"
  private const val NO_SPACE_BEFORE = ".,!?;:)]}\"'"

  data class Result(val text: String, val cursor: Int)

  fun insertEmote(text: String, selectionStart: Int, selectionEnd: Int, slug: String): Result {
    val before = text.substring(0, selectionStart)
    val after = text.substring(selectionEnd)

    val inserted = buildString {
      if (before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in NO_SPACE_AFTER) {
        append(' ')
      }
      append('[').append(slug).append(']')
      if (after.isEmpty() || (!after.first().isWhitespace() && after.first() !in NO_SPACE_BEFORE)) {
        append(' ')
      }
    }

    return Result(before + inserted + after, before.length + inserted.length)
  }

  /**
   * There is no request for voting, a vote is a reply with "+1" or "-1" under the quote.
   * */
  fun insertVote(text: String, selectionStart: Int, selectionEnd: Int, postNo: Long, up: Boolean): Result {
    val before = text.substring(0, selectionStart)
    val after = text.substring(selectionEnd)

    val inserted = buildString {
      if (before.isNotEmpty() && !before.endsWith('\n')) {
        append('\n')
      }
      append(">>").append(postNo).append('\n')
      append(if (up) "+1" else "-1").append('\n')
    }

    return Result(before + inserted + after, before.length + inserted.length)
  }
}
