package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.parser.CommentParser
import com.github.k1rakishou.chan.core.site.parser.style.StyleRule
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
  }
}
