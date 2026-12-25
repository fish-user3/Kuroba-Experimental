package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.core.site.SiteConfiguration
import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.SiteUrlHandler
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.DefaultPostParser
import com.github.k1rakishou.chan.core.site.parser.PostParser
import com.github.k1rakishou.chan.core.site.parser.SiteApi
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.site.SiteBoards
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import okhttp3.HttpUrl
import okhttp3.Request

/**
 * "Gigglegrid Next" engine. It provides a read-only 4chan compatible JSON API.
 */
abstract class BaseGigglegridSite(defaultDomain: String) : CommonSite(defaultDomain) {
  override val enabled: Boolean = true
  // There is no /favicon.ico
  override val siteIconUrl: HttpUrl
    get() = currentDomain.newBuilder().addPathSegment("asset").addPathSegment(FAVICON_ASSET).build()
  override val commentParserType = SiteConfiguration.CommentParserType.Default
  override val catalogType = SiteConfiguration.CatalogType.Static
  override val chunkedDownloaderConfig = SiteConfiguration.ChunkedDownloaderConfig(
    enabled = true,
    siteSendsCorrectFileSizeInBytes = true
  )
  override val urlHandler: SiteUrlHandler by lazy { GigglegridUrlHandler(this) }
  override val endpoints: SiteEndpoints by lazy { GigglegridEndpoints(this) }
  override val api: SiteApi by lazy { GigglegridApi(this) }
  override val actions: SiteActions by lazy { GigglegridActions(this) }
  override val postParser: PostParser by lazy {
    DefaultPostParser(
      kurobaSettings = kurobaSettings,
      archivesManager = archivesManager,
      commentParser = GigglegridCommentParser(kurobaSettings)
    )
  }

  private class GigglegridActions(site: CommonSite) : CommonActions(site) {
    override suspend fun boards(): Flow<SiteBoards> {
      val siteBoards = GigglegridBoardsRequest(
        siteDescriptor = site.descriptor,
        boardManager = site.boardManager,
        request = Request.Builder().url(site.endpoints.boards().toString()).get().build(),
        proxiedOkHttpClient = site.proxiedOkHttpClient
      )
        .execute()
        .mapErrorToValue { error -> SiteBoards.Result.Error(error) }

      return flowOf(siteBoards)
    }

    override fun postAuthenticate(): SiteAuthentication {
      return SiteAuthentication.fromNone()
    }
  }

  private class GigglegridUrlHandler(site: CommonSite) : CommonSiteUrlHandler(site) {
    override fun desktopUrl(chanDescriptor: ChanDescriptor, postNo: Long?, postSubNo: Long?): String? {
      return when (chanDescriptor) {
        is ChanDescriptor.CatalogDescriptor -> {
          rootUrl.newBuilder()
            .addPathSegment(chanDescriptor.boardCode())
            .toString()
        }
        is ChanDescriptor.ThreadDescriptor -> {
          val builder = rootUrl.newBuilder()
            .addPathSegment(chanDescriptor.boardCode())
            .addPathSegment("thread")
            .addPathSegment(chanDescriptor.threadNo.toString())

          if (postNo != null) {
            builder.fragment("p$postNo")
          }

          builder.toString()
        }
        else -> null
      }
    }
  }

  companion object {
    private const val FAVICON_ASSET = "9b1ec7cf37ed5ddbd58802e75a15c63ceb3b1f0b8c9fe9fa2966dc5d39fa4242"
  }
}
