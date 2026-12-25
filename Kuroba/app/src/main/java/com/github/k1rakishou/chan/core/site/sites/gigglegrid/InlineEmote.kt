package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import okhttp3.HttpUrl
import org.jsoup.Jsoup

/**
 * [code] is the text the emote was replaced with by [GigglegridCommentParser], e.g. "[laugh]".
 * */
data class InlineEmote(val code: String, val imageUrl: HttpUrl) {

  companion object {
    private const val MAX_EMOTES_PER_POST = 32
    private const val MIN_CODE_LENGTH = 2
    private const val MAX_CODE_LENGTH = 128
    private val EMOTE_PATH_REGEX = Regex("/emote/([0-9a-f]{64})")

    /**
     * Only the emotes hosted by the site itself are loaded. The path is checked too, so that a comment can't be used to
     * make the app send a request to some other place.
     * */
    fun parse(unparsedComment: String?, siteUrl: HttpUrl): List<InlineEmote> {
      if (unparsedComment == null || !unparsedComment.contains("/emote/")) {
        return emptyList()
      }

      return Jsoup.parseBodyFragment(unparsedComment)
        .select("img.emote")
        .mapNotNull { img ->
          val code = img.attr("alt")
          val emoteId = EMOTE_PATH_REGEX.matchEntire(img.attr("src"))?.groupValues?.get(1)

          if (emoteId == null || code.isBlank() || code.length !in MIN_CODE_LENGTH..MAX_CODE_LENGTH) {
            return@mapNotNull null
          }

          val imageUrl = siteUrl.newBuilder()
            .encodedPath("/")
            .addPathSegment("emote")
            .addPathSegment(emoteId)
            .build()

          return@mapNotNull InlineEmote(code, imageUrl)
        }
        .distinctBy { emote -> emote.code }
        .take(MAX_EMOTES_PER_POST)
    }
  }
}
