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
    addRule(markupRule("redtext", "red").bold().foregroundColorId(ChanThemeColorId.AccentColor))
    addRule(markupRule("spoiler").link(PostLinkable.Type.SPOILER))
    addRule(markupRule("bold").bold())
    addRule(markupRule("italic").italic())
    addRule(markupRule("underline").underline())
    addRule(markupRule("strikethrough").strikeThrough())
    addRule(markupRule("code").monospace())
    addRule(markupRule("sjis", "aa").monospace())

    TEXT_COLORS.forEach { (names, colors) ->
      addRule(markupRule(names.first, names.second).bold().colored(colors))
    }

    // Those two are sent with the class names of vichan and are not bold
    addRule(StyleRule.tagRule("span").withCssClass("orangetext").withCssClass("oy-markup-orange").colored(ORANGE))
    addRule(StyleRule.tagRule("span").withCssClass("pinktext").withCssClass("oy-markup-pink").colored(PINK))
  }

  // The API uses the first name, the pages of the site use the second one
  private fun markupRule(kind: String, cssName: String = kind): StyleRule {
    return StyleRule.tagRule("span").withCssClass("oy-$kind").withCssClass("oy-markup-$cssName")
  }

  private fun StyleRule.colored(colors: List<Long>): StyleRule {
    return action { _, _, text, _ -> text?.let { colorize(text, colors) } }
  }

  companion object {
    private val ORANGE = listOf(0xFFE67E00)
    private val PINK = listOf(0xFFE84E9A)
    private val RAINBOW = listOf(0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF1E88E5, 0xFF5E35B1, 0xFFD81B60)

    // The same colors as on the site, except for the blue and the yellow ones which can't be read on some of the themes
    private val TEXT_COLORS = mapOf(
      ("bluetext" to "blue") to listOf(0xFF3B5BDB),
      ("purpletext" to "purple") to listOf(0xFFAE00A9),
      ("neongreen" to "neongreen") to listOf(0xFF1BFF00),
      ("yellowtext" to "yellow") to listOf(0xFFD4A106),
      ("glow" to "glow") to listOf(0xFF00FE20),
      ("discord_ping" to "ping") to listOf(0xFF7289DA),
      ("rainbow" to "rainbow") to RAINBOW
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
