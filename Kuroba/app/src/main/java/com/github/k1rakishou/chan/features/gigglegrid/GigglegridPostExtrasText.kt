package com.github.k1rakishou.chan.features.gigglegrid

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.LineBackgroundSpan
import android.text.style.StyleSpan
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPoll
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostExtras
import com.github.k1rakishou.chan.ui.helper.AppResources
import com.github.k1rakishou.core_spannable.PostLinkable
import com.github.k1rakishou.core_themes.ThemeEngine

/**
 * Shows [GigglegridPostExtras] as a part of the post's comment.
 * */
class GigglegridPostExtrasText(
  private val appResources: AppResources,
  private val themeEngine: () -> ThemeEngine
) {

  /**
   * @return [comment] with up to date [extras]. The catalog only shows the beginning of a long comment, so they are at
   * the top there.
   * */
  fun apply(
    comment: CharSequence,
    extras: GigglegridPostExtras?,
    postUrl: String,
    isCatalog: Boolean,
    ownVote: Boolean? = null,
    now: Long = System.currentTimeMillis()
  ): CharSequence {
    val commentWithoutExtras = strip(comment)
    if (extras == null || extras.isEmpty) {
      return commentWithoutExtras
    }

    val text = build(extras, postUrl, isCatalog, ownVote, now)
    if (text.isEmpty()) {
      return commentWithoutExtras
    }

    if (commentWithoutExtras.isNotEmpty()) {
      if (isCatalog) {
        text.append("\n\n")
      } else {
        text.insert(0, "\n\n")
      }
    }
    text.setSpan(ExtrasSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    val result = SpannableStringBuilder(commentWithoutExtras)
    result.insert(if (isCatalog) 0 else result.length, text)
    return result
  }

  private fun build(
    extras: GigglegridPostExtras,
    postUrl: String,
    isCatalog: Boolean,
    ownVote: Boolean?,
    now: Long
  ): SpannableStringBuilder {
    val lines = mutableListOf<CharSequence>()

    fun action(text: String, action: GigglegridLinkable.Action): CharSequence {
      val builder = SpannableStringBuilder(text)
      if (!isCatalog) {
        val linkable = GigglegridLinkable(text, postUrl, action)
        builder.setSpan(linkable, 0, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
      return builder
    }

    extras.poll?.let { poll ->
      if (isCatalog) {
        lines += appResources.string(R.string.gigglegrid_poll_in_catalog, poll.question)
        return@let
      }

      lines += buildPoll(poll, now)

      val canVote = !poll.hasVoted && !poll.isClosedAt(now)
      lines += action(
        text = appResources.string(if (canVote) R.string.gigglegrid_poll_vote else R.string.gigglegrid_poll_details),
        action = GigglegridLinkable.Action.OpenPoll
      )
    }

    extras.voiceChat?.let { voiceChat ->
      val title = voiceChat.title.ifEmpty { appResources.string(R.string.gigglegrid_voice_chat) }

      if (voiceChat.isEnded) {
        lines += appResources.string(R.string.gigglegrid_voice_chat_ended, title)
      } else {
        lines += action(
          text = appResources.string(R.string.gigglegrid_voice_chat_live, title, voiceChat.participants),
          action = GigglegridLinkable.Action.OpenVoiceChat
        )
      }
    }

    extras.game?.let { game ->
      val title = game.title.ifEmpty { appResources.string(R.string.gigglegrid_game) }
      lines += action(appResources.string(R.string.gigglegrid_game_line, title), GigglegridLinkable.Action.OpenSitePage)
    }

    extras.playerTitle?.let { playerTitle ->
      lines += action(appResources.string(R.string.gigglegrid_player_line, playerTitle), GigglegridLinkable.Action.OpenPlayer)
    }

    if (extras.score != null && !isCatalog) {
      lines += SpannableStringBuilder()
        .append(action(" \u25B2 ", GigglegridLinkable.Action.VoteUp))
        .append(" ${extras.score} ")
        .append(action(" \u25BC ", GigglegridLinkable.Action.VoteDown))
        .append(if (ownVote == null) "" else appResources.string(R.string.gigglegrid_own_vote, if (ownVote) "+1" else "-1"))
    }

    val builder = SpannableStringBuilder()
    lines.forEach { line ->
      if (builder.isNotEmpty()) {
        builder.append('\n')
      }
      builder.append(line)
    }
    return builder
  }

  private fun buildPoll(poll: GigglegridPoll, now: Long): CharSequence {
    val builder = SpannableStringBuilder()
    builder.append(poll.question.ifEmpty { appResources.string(R.string.gigglegrid_poll) })
    builder.setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

    poll.options.forEach { option ->
      builder.append('\n')
      val start = builder.length
      builder.append(optionMark(option.index in poll.viewerChoices, poll.multipleChoice))
      builder.append(option.label)

      if (option.count != null) {
        val percent = poll.percentOf(option)
        builder.append(" \u2014 ${option.count} ($percent%)")
        builder.setSpan(
          PollBarSpan(percent / 100f) { themeEngine().chanTheme.accentColor },
          start,
          builder.length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
      }
    }

    return builder.append('\n').append(pollStatus(appResources, poll, now))
  }

  private class ExtrasSpan

  private class PollBarSpan(private val fraction: Float, private val color: () -> Int) : LineBackgroundSpan {
    override fun drawBackground(
      canvas: Canvas,
      paint: Paint,
      left: Int,
      right: Int,
      top: Int,
      baseline: Int,
      bottom: Int,
      text: CharSequence,
      start: Int,
      end: Int,
      lineNumber: Int
    ) {
      val prevColor = paint.color
      paint.color = (color() and 0x00FFFFFF) or BAR_ALPHA
      canvas.drawRect(left.toFloat(), top.toFloat(), left + (right - left) * fraction, bottom.toFloat(), paint)
      paint.color = prevColor
    }
  }

  companion object {
    private const val BAR_ALPHA = 0x50000000

    /**
     * The extras are not a part of what the author of the post has written, so they must not be quoted or copied.
     * */
    fun strip(comment: CharSequence): CharSequence {
      val spanned = comment as? Spanned
        ?: return comment

      val spans = spanned.getSpans(0, spanned.length, ExtrasSpan::class.java)
      if (spans.isEmpty()) {
        return comment
      }

      val builder = SpannableStringBuilder(comment)
      spans.forEach { span ->
        builder.delete(builder.getSpanStart(span), builder.getSpanEnd(span))
        builder.removeSpan(span)
      }
      return builder
    }

    fun optionMark(isSelected: Boolean, multipleChoice: Boolean): String {
      return when {
        multipleChoice -> if (isSelected) "\u2611 " else "\u2610 "
        else -> if (isSelected) "\u25C9 " else "\u25CB "
      }
    }

    fun pollStatus(appResources: AppResources, poll: GigglegridPoll, now: Long): String {
      return buildList {
        add(appResources.string(R.string.gigglegrid_poll_voters, poll.totalVoters))
        if (poll.multipleChoice) {
          add(appResources.string(R.string.gigglegrid_poll_multiple_choice))
        }
        if (poll.isClosedAt(now)) {
          add(appResources.string(R.string.gigglegrid_poll_closed))
        }
        if (!poll.resultsVisible) {
          val isShownLater = poll.resultsVisibility == "on_expiry"
          add(appResources.string(if (isShownLater) R.string.gigglegrid_poll_hidden_until_end else R.string.gigglegrid_poll_hidden))
        }
      }.joinToString(separator = " \u00B7 ")
    }
  }
}

/**
 * Opens a window of the app instead of the link.
 * */
class GigglegridLinkable(
  key: CharSequence,
  postUrl: String,
  val action: Action
) : PostLinkable(key, Value.StringValue(postUrl), Type.LINK, false) {

  override fun updateDrawState(ds: TextPaint) {
    super.updateDrawState(ds)
    ds.isUnderlineText = action != Action.VoteUp && action != Action.VoteDown
  }

  // Must be different from each other even though all of them have the same link
  override fun equals(other: Any?): Boolean {
    return other is GigglegridLinkable && other.action == action && super.equals(other)
  }

  override fun hashCode(): Int = 31 * super.hashCode() + action.hashCode()

  enum class Action {
    OpenPoll,
    OpenPlayer,
    OpenSitePage,
    OpenVoiceChat,
    VoteUp,
    VoteDown
  }
}
