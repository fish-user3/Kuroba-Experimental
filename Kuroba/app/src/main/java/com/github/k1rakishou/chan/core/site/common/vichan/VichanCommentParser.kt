package com.github.k1rakishou.chan.core.site.common.vichan

import android.text.SpannableString
import android.text.Spanned
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.parser.CommentParser
import com.github.k1rakishou.chan.core.site.parser.ICommentParser
import com.github.k1rakishou.chan.core.site.parser.style.StyleRule.Companion.tagRule
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.core_parser.comment.HtmlTag
import com.github.k1rakishou.core_spannable.PostLinkable
import com.github.k1rakishou.core_themes.ChanThemeColorId
import com.github.k1rakishou.model.data.post.ChanPostBuilder
import com.github.k1rakishou.v2.KurobaSettings
import java.util.regex.Pattern

open class VichanCommentParser(kurobaSettings: KurobaSettings) : CommentParser(kurobaSettings), ICommentParser {
  init {
    addDefaultRules()

    addRule(
      tagRule("p")
        .withCssClass("quote")
        .foregroundColorId(ChanThemeColorId.PostInlineQuoteColor)
        .linkify()
    )
    addRule(
      tagRule("span")
        .withCssClass("heading")
        .bold()
        .foregroundColorId(ChanThemeColorId.AccentColor)
    )
  }

  public override fun getQuotePattern(): Pattern {
    return QUOTE_PATTERN
  }

  public override fun getFullQuotePattern(): Pattern {
    return FULL_QUOTE_PATTERN
  }

  // The path is the same as on the site, it's opened by the app
  override fun handleIframe(post: ChanPostBuilder, anchorTag: HtmlTag): CharSequence {
    val pollId = pollIdOrNull(anchorTag.attrUnescapedOrNull("src").orEmpty())
      ?: return super.handleIframe(post, anchorTag)

    val linkable = PostLinkable(
      key = getString(R.string.vichan_poll_show),
      linkableValue = PostLinkable.Value.StringValue(pollPath(pollId)),
      type = PostLinkable.Type.LINK,
      revealTextSpoilers = false
    )
    val text = SpannableString("\uD83D\uDCCA ${linkable.key}\n")
    text.setSpan(linkable, 0, text.length - 1, (250 shl Spanned.SPAN_PRIORITY_SHIFT) and Spanned.SPAN_PRIORITY)
    post.addLinkable(linkable)
    return text
  }

  companion object {
    private val POLL_REGEX = Regex("/poll\\.php\\?id=(\\d{1,18})")

    fun pollIdOrNull(link: String): Long? = POLL_REGEX.matchEntire(link)?.groupValues?.get(1)?.toLongOrNull()

    private fun pollPath(id: Long): String = "/poll.php?id=$id"

    private val QUOTE_PATTERN: Pattern = Pattern.compile("#(\\d+)")
    private val FULL_QUOTE_PATTERN: Pattern = Pattern.compile("/(\\w+)/\\w+/(\\d+)\\.html#(\\d+)")
  }
}
