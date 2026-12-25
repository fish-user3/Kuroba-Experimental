package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.vichan.VichanApi
import com.github.k1rakishou.common.jsonArray
import com.github.k1rakishou.common.jsonObject
import com.github.k1rakishou.model.data.board.ChanBoard
import com.github.k1rakishou.model.data.post.ChanPostBuilder
import com.github.k1rakishou.model.data.post.ChanPostHttpIcon
import com.google.gson.stream.JsonReader

open class GigglegridApi(
  commonSite: CommonSite
) : VichanApi(commonSite) {

  override fun otherPostKey(
    name: String,
    reader: JsonReader,
    builder: ChanPostBuilder,
    board: ChanBoard?,
    endpoints: SiteEndpoints
  ) {
    if (name == "vrils") {
      readVrils(reader, builder)
    } else {
      reader.skipValue()
    }
  }

  /**
   * "Vrils" are the flags a poster picked, a post may have many of them.
   */
  private fun readVrils(reader: JsonReader, builder: ChanPostBuilder) {
    reader.jsonArray {
      while (hasNext()) {
        jsonObject {
          var label = ""
          var imagePath = ""

          while (hasNext()) {
            when (nextName()) {
              "label" -> label = nextString()
              "image_url" -> imagePath = nextString()
              else -> skipValue()
            }
          }

          // The country is also sent separately ("country"/"country_name") and is handled by VichanApi
          if (imagePath.isNotEmpty() && !imagePath.startsWith(COUNTRY_FLAGS_PATH)) {
            val iconUrl = site.currentDomain.resolve(imagePath)

            // Never load icons from other hosts, that would leak the user's IP address to them
            if (iconUrl != null && iconUrl.isHttps && iconUrl.host == site.currentDomain.host) {
              builder.addHttpIcon(ChanPostHttpIcon(iconUrl, label))
            }
          }
        }
      }
    }
  }

  companion object {
    private const val COUNTRY_FLAGS_PATH = "/flags/country/"
  }
}
