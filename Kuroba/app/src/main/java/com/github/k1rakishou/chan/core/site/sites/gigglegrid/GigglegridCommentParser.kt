package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import android.text.SpannableStringBuilder
import android.text.Spanned
import com.github.k1rakishou.chan.core.site.parser.CommentParser
import com.github.k1rakishou.chan.core.site.parser.style.StyleRule
import com.github.k1rakishou.core_spannable.ForegroundColorSpanHashed
import com.github.k1rakishou.core_spannable.PostLinkable
import com.github.k1rakishou.core_themes.ChanThemeColorId
import com.github.k1rakishou.v2.KurobaSettings

class GigglegridCommentParser(kurobaSettings: KurobaSettings) : CommentParser(kurobaSettings) {
  init {
    addDefaultRules()

    // InlineEmoteLoader replaces the text code with the image once it is loaded
    addRule(
      StyleRule.tagRule("img")
        .withCssClass("emote")
        .action { _, _, _, imgTag -> imgTag.attrUnescapedOrNull("alt") }
    )
    addRule(
      StyleRule.tagRule("span")
        .withCssClass("oy-redtext")
        .bold()
        .foregroundColorId(ChanThemeColorId.AccentColor)
    )
    addRule(StyleRule.tagRule("span").withCssClass("oy-spoiler").link(PostLinkable.Type.SPOILER))
    addRule(StyleRule.tagRule("span").withCssClass("oy-bold").bold())
    addRule(StyleRule.tagRule("span").withCssClass("oy-italic").italic())
    addRule(StyleRule.tagRule("span").withCssClass("oy-underline").underline())
    addRule(StyleRule.tagRule("span").withCssClass("oy-strikethrough").strikeThrough())
    addRule(StyleRule.tagRule("span").withCssClass("oy-glow").bold())

    TEXT_COLORS.forEach { (cssClass, colors) ->
      addRule(
        StyleRule.tagRule("span")
          .withCssClass(cssClass)
          .bold()
          .action { _, _, text, _ -> text?.let { colorize(text, colors) } }
      )
    }
  }

  companion object {
    private val RAINBOW = listOf(0xFFE53935, 0xFFFB8C00, 0xFFC0A000, 0xFF43A047, 0xFF1E88E5, 0xFF8E24AA)

    private val TEXT_COLORS = mapOf(
      "oy-bluetext" to listOf(0xFF3B82F6),
      "oy-purpletext" to listOf(0xFFA855F7),
      "oy-neongreen" to listOf(0xFF22C55E),
      "oy-yellowtext" to listOf(0xFFD4A106),
      "oy-discord_ping" to listOf(0xFF7289DA),
      "oy-rainbow" to RAINBOW
    )

    // The spans are needed for every character, so don't do it for the whole wall of text
    private const val MAX_RAINBOW_LENGTH = 300

    internal fun colorize(text: CharSequence, colors: List<Long>): CharSequence {
      val result = SpannableStringBuilder(text)
      if (colors.size == 1 || text.length > MAX_RAINBOW_LENGTH) {
        result.setSpan(ForegroundColorSpanHashed(colors.first().toInt()), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return result
      }

      text.indices.forEach { index ->
        val color = colors[index % colors.size].toInt()
        result.setSpan(ForegroundColorSpanHashed(color), index, index + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
      return result
    }
  }
}
