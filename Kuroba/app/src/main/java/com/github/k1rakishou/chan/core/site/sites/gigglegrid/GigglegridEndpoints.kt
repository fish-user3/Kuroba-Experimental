package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.vichan.VichanEndpoints
import com.github.k1rakishou.common.AppConstants
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import okhttp3.HttpUrl
import java.util.Locale

class GigglegridEndpoints(
  site: CommonSite
) : VichanEndpoints(site) {

  override fun thread(
    threadDescriptor: ChanDescriptor.ThreadDescriptor,
    contentType: SiteEndpoints.ContentType,
    archive: Boolean
  ): HttpUrl? {
    return root.builder()
      .s(threadDescriptor.boardCode())
      .s("thread")
      .s(threadDescriptor.threadNo.toString() + ".json")
      .url()
  }

  override fun imageUrl(boardDescriptor: BoardDescriptor, arg: Map<String, String>?): HttpUrl {
    requireNotNull(arg) { "arg is null" }

    return root.builder()
      .s(boardDescriptor.boardCode)
      .s(arg["tim"] + "." + arg["ext"])
      .url()
  }

  override fun thumbnailUrl(
    boardDescriptor: BoardDescriptor,
    spoiler: Boolean,
    customSpoilers: Int,
    arg: Map<String, String>?
  ): HttpUrl {
    requireNotNull(arg) { "arg is null" }

    if (spoiler) {
      // The site has no spoiler image, it blurs the real thumbnail instead
      return AppConstants.INLINED_IMAGE_THUMBNAIL_URL
    }

    return root.builder()
      .s(boardDescriptor.boardCode)
      .s(arg["tim"] + "s.jpg")
      .url()
  }

  override fun icon(icon: String, arg: Map<String, String>?): HttpUrl {
    requireNotNull(arg) { "arg is null" }

    val countryCode = requireNotNull(arg["country_code"]) { "Bad arg map: $arg" }

    return root.builder()
      .s("flags")
      .s("country")
      .s(countryCode.lowercase(Locale.ENGLISH) + ".png")
      .url()
  }

  override fun reply(chanDescriptor: ChanDescriptor): HttpUrl {
    val threads = root.builder()
      .s("api")
      .s("v1")
      .s("boards")
      .s(chanDescriptor.boardCode())
      .s("threads")

    return when (chanDescriptor) {
      is ChanDescriptor.CatalogDescriptor -> threads.url()
      is ChanDescriptor.ThreadDescriptor -> threads.s(chanDescriptor.threadNo.toString()).s("replies").url()
      is ChanDescriptor.CompositeCatalogDescriptor -> error("Can't post in $chanDescriptor")
    }
  }

  override fun boards(): HttpUrl {
    return root.builder().s("boards.json").url()
  }
}
