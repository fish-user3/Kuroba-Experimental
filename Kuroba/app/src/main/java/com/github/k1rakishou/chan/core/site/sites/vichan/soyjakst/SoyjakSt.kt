package com.github.k1rakishou.chan.core.site.sites.vichan.soyjakst

import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.SiteConfiguration
import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.common.vichan.VichanEndpoints
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPageActions
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPostDrafts
import com.github.k1rakishou.chan.core.site.common.vichan.VichanThumbnailUrls
import com.github.k1rakishou.chan.core.site.limitations.ConstantAttachablesCount
import com.github.k1rakishou.chan.core.site.limitations.ConstantMaxTotalSizeInfo
import com.github.k1rakishou.chan.core.site.limitations.PostingLimitationConfig
import com.github.k1rakishou.chan.core.site.parser.SiteApi
import com.github.k1rakishou.chan.core.site.sites.vichan.BaseVichanSite
import com.github.k1rakishou.model.data.board.ChanBoard
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor.CatalogDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor.ThreadDescriptor
import okhttp3.HttpUrl

/**
 * Successor of [com.github.k1rakishou.chan.core.site.sites.vichan.soyjakparty.SoyjakParty], the site moved from
 * soyjak.party to soyjak.st.
 */
class SoyjakSt : BaseVichanSite(
  defaultDomain = "https://soyjak.st"
) {
  private val boards by lazy {
    buildList {
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "q"), "the 'party"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "soy"), "soyjaks"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "jak"), "jaks"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "qa"), "question & answer"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "r"), "requests and soy art"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "caca"), "cacaborea"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "a"), "tranime"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "raid"), "raid: shadow legends"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "int"), "international"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "mtv"), "music, television, video games"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "pol"), "international politics"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "sci"), "soyence and technology"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "craft"), "minecraft"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "fnac"), "five nights at cobson's"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "nate"), "coals"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "date"), "dating"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "incel"), "internet celebrities"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "biz"), "business inquiries"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "fit"), "fitness, health and irl"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "r9k"), "robot9999"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "sude"), "soychan 2004"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "tech"), "soyence and technology"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "v"), "vidya games"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "x"), "paranormal/schizo"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "news"), "soy news"))
      add(ChanBoard.create(BoardDescriptor.create(descriptor.siteName, "chive"), "archive"))
    }
  }

  override val enabled: Boolean = true
  override val name: String = SITE_NAME
  override val urlHandler by lazy { SoyjakStUrlHandler(this) }
  override val endpoints by lazy { SoyjakStEndpoints(this) }
  override val staticBoards = boards

  // The file sizes in the api may be wrong, the end of an image is missing then
  override val chunkedDownloaderConfig = SiteConfiguration.ChunkedDownloaderConfig(
    enabled = false,
    siteSendsCorrectFileSizeInBytes = false
  )
  override val api: SiteApi by lazy { SoyjakStApi(this) }
  val postDrafts = VichanPostDrafts()
  override val actions: SiteActions by lazy {
    // "Integrity payload missing" otherwise
    VichanPageActions(this, postDrafts)
  }

  // The real limits are unknown, the site will complain if there is too much
  override val postingLimitationConfig by lazy {
    PostingLimitationConfig(
      postMaxAttachables = ConstantAttachablesCount(4),
      postMaxAttachablesTotalSize = ConstantMaxTotalSizeInfo(50L * 1000 * 1000)
    )
  }

  fun pollUrl(pollId: Long): HttpUrl {
    return urlHandler.rootUrl.newBuilder()
      .encodedPath("/poll.php")
      .addQueryParameter("id", pollId.toString())
      .build()
  }

  override fun hasSiteFeature(siteFeature: SiteConfiguration.SiteFeature): Boolean {
    return super.hasSiteFeature(siteFeature)
      || siteFeature == SiteConfiguration.SiteFeature.Posting
  }

  class SoyjakStEndpoints(
    soyjakSt: SoyjakSt
  ) : VichanEndpoints(soyjakSt) {
    private val thumbnailUrls = VichanThumbnailUrls()

    override fun imageUrlCandidates(url: HttpUrl): List<HttpUrl> = thumbnailUrls.candidates(url)

    override fun onImageUrlFound(url: HttpUrl, actualUrl: HttpUrl) = thumbnailUrls.onFound(url, actualUrl)

    override fun thumbnailUrl(
      boardDescriptor: BoardDescriptor,
      spoiler: Boolean,
      customSpoilers: Int,
      arg: Map<String, String>?
    ): HttpUrl {
      requireNotNull(arg)

      val thumbnailName = arg.get("thumb")
      if (thumbnailName != null && THUMBNAIL_NAME_REGEX.matches(thumbnailName)) {
        return root.builder()
          .s(boardDescriptor.boardCode)
          .s("thumb")
          .s(thumbnailName)
          .url()
      }

      val extension = when (arg.get("ext")) {
        "jpg", "jpeg", "gif", "webp" -> "." + arg.get("ext")
        "webm", "mp4" -> ".jpg"
        else -> ".png"
      }
      return root.builder()
        .s(boardDescriptor.boardCode)
        .s("thumb")
        .s(arg.get("tim") + extension)
        .url()
    }

    override fun thread(
      threadDescriptor: ThreadDescriptor,
      contentType: SiteEndpoints.ContentType,
      archive: Boolean
    ): HttpUrl? {
      return root.builder()
        .s(threadDescriptor.boardCode())
        .s("thread")
        .s(threadDescriptor.threadNo.toString() + ".json")
        .url()
    }
  }

  class SoyjakStUrlHandler(soyjakSt: SoyjakSt) : CommonSiteUrlHandler(soyjakSt) {
    override fun desktopUrl(chanDescriptor: ChanDescriptor, postNo: Long?, postSubNo: Long?): String? {
      when (chanDescriptor) {
        is CatalogDescriptor -> {
          return rootUrl.newBuilder()
            .addPathSegment(chanDescriptor.boardCode())
            .toString()
        }
        is ThreadDescriptor -> {
          return rootUrl.newBuilder()
            .addPathSegment(chanDescriptor.boardCode())
            .addPathSegment("thread")
            .addPathSegment(chanDescriptor.threadNo.toString() + ".html")
            .toString()
        }
        else -> {
          return null
        }
      }
    }
  }

  companion object {
    private val THUMBNAIL_NAME_REGEX = Regex("[A-Za-z0-9_-]+\\.(webp|jpg|jpeg|png|gif)")
    const val SITE_NAME: String = "Soyjak.st"
  }
}
