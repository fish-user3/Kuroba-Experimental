package com.github.k1rakishou.chan.core.site.sites.vichan.soyjakst

import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.vichan.VichanApi
import com.github.k1rakishou.model.data.board.ChanBoard
import com.github.k1rakishou.model.data.post.ChanPostBuilder
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

class SoyjakStApi(
  commonSite: CommonSite
) : VichanApi(commonSite) {

  override fun otherPostKey(
    name: String,
    reader: JsonReader,
    builder: ChanPostBuilder,
    board: ChanBoard?,
    endpoints: SiteEndpoints
  ) {
    when {
      name == "locked" && reader.peek() == JsonToken.NUMBER -> builder.closed(reader.nextString() == "1")
      // Goes after the comment
      name == "embed" && reader.peek() == JsonToken.STRING -> {
        val url = embeddedVideoUrl(reader.nextString())
          ?: return
        val comment = builder.postCommentBuilder.getUnparsedComment()
        val separator = if (comment.isEmpty()) "" else "<br>"
        builder.comment("$comment$separator<a href=\"$url\">$url</a>")
      }
      else -> reader.skipValue()
    }
  }

  companion object {
    private val YOUTUBE_ID_REGEX = Regex("data-video=\"([A-Za-z0-9_-]{11})\"")

    /**
     * Only the id is used, the html of the site is never put into the comment
     * */
    internal fun embeddedVideoUrl(embedHtml: String): String? {
      val id = YOUTUBE_ID_REGEX.find(embedHtml.take(4096))?.groupValues?.get(1)
        ?: return null
      return "https://youtu.be/$id"
    }
  }
}
