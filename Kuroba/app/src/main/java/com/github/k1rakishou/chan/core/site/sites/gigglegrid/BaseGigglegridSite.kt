package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import android.util.AndroidRuntimeException
import android.webkit.CookieManager
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.core.site.SiteConfiguration
import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.SiteUrlHandler
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.DefaultPostParser
import com.github.k1rakishou.chan.core.site.http.DeleteRequest
import com.github.k1rakishou.chan.core.site.http.DeleteResponse
import com.github.k1rakishou.chan.core.site.http.HttpCall
import com.github.k1rakishou.chan.core.site.http.report.PostReportData
import com.github.k1rakishou.chan.core.site.http.report.PostReportResult
import com.github.k1rakishou.chan.core.site.limitations.ConstantAttachablesCount
import com.github.k1rakishou.chan.core.site.limitations.ConstantMaxTotalSizeInfo
import com.github.k1rakishou.chan.core.site.limitations.PostingLimitationConfig
import com.github.k1rakishou.chan.core.site.parser.PostParser
import com.github.k1rakishou.chan.core.site.parser.SiteApi
import com.github.k1rakishou.chan.core.site.sites.archive.NativeArchivePostList
import com.github.k1rakishou.chan.core.site.sites.search.GigglegridSearchParams
import com.github.k1rakishou.chan.core.site.sites.search.SearchError
import com.github.k1rakishou.chan.core.site.sites.search.SearchParams
import com.github.k1rakishou.chan.core.site.sites.search.SearchResult
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.ModularResult
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.github.k1rakishou.model.data.site.SiteBoards
import com.github.k1rakishou.v2.parameters.ReplyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.IOException

/**
 * "Gigglegrid Next" engine. Reading is done through its 4chan compatible JSON API, posting through its own API.
 */
abstract class BaseGigglegridSite(defaultDomain: String) : CommonSite(defaultDomain) {
  override val enabled: Boolean = true

  // There is no /favicon.ico
  override val siteIconUrl: HttpUrl
    get() = currentDomain.newBuilder().addPathSegment("asset").addPathSegment(FAVICON_ASSET).build()
  override val commentParserType = SiteConfiguration.CommentParserType.Default
  override val catalogType = SiteConfiguration.CatalogType.Static
  override val globalSearchType = SiteConfiguration.GlobalSearchType.SimpleQueryBoardSearch
  override val chunkedDownloaderConfig = SiteConfiguration.ChunkedDownloaderConfig(
    enabled = true,
    siteSendsCorrectFileSizeInBytes = true
  )
  override val postingLimitationConfig by lazy {
    PostingLimitationConfig(
      postMaxAttachables = ConstantAttachablesCount(MAX_FILES_PER_POST),
      postMaxAttachablesTotalSize = ConstantMaxTotalSizeInfo(MAX_FILES_PER_POST * MAX_FILE_SIZE)
    )
  }
  override val settings by lazy { GigglegridSiteSettings(descriptor, dependencies) }
  val postingClient by lazy {
    GigglegridPostingClient(
      baseUrl = currentDomain,
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String? = settings.postingCookies.get(host)
        override suspend fun save(host: String, cookies: String) = settings.postingCookies.put(host, cookies)
      },
      okHttpClient = { proxiedOkHttpClient.okHttpClient() },
      modifyRequest = { requestBuilder -> requestModifier.modifyGenericRequest(this, requestBuilder) }
    )
  }
  val features by lazy {
    GigglegridFeatures(
      siteUrl = { currentDomain },
      client = { postingClient },
      ownVotes = GigglegridOwnVotes(
        load = { boardCode -> settings.ownVotes.get(boardCode) },
        save = { boardCode, votes -> settings.ownVotes.put(boardCode, votes) }
      )
    )
  }
  val accounts by lazy { GigglegridAccounts(client = { postingClient }) }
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

  override fun hasSiteFeature(siteFeature: SiteConfiguration.SiteFeature): Boolean {
    return super.hasSiteFeature(siteFeature)
      || siteFeature == SiteConfiguration.SiteFeature.Posting
      || siteFeature == SiteConfiguration.SiteFeature.PostReporting
      || siteFeature == SiteConfiguration.SiteFeature.PostDeletion
  }

  private class GigglegridActions(private val gigglegridSite: BaseGigglegridSite) : CommonActions(gigglegridSite) {
    private val captchaFlow = GigglegridCaptchaFlow(gigglegridSite)

    override suspend fun post(replyChanDescriptor: ChanDescriptor, replyMode: ReplyMode): Flow<SiteActions.PostResult> {
      val replyUrl = requireNotNull(site.endpoints.reply(replyChanDescriptor))

      return flow {
        val replyCall = GigglegridReplyCall(gigglegridSite, replyChanDescriptor, replyUrl)
        val results = site.httpCallManager.makePostHttpCallWithProgress(replyCall, replyChanDescriptor)
        emitAll(results.filterNot { replyCall.needsToUploadAgain })

        if (replyCall.needsToUploadAgain) {
          val secondReplyCall = GigglegridReplyCall(gigglegridSite, replyChanDescriptor, replyUrl, reuseUploadedFiles = false)
          emitAll(site.httpCallManager.makePostHttpCallWithProgress(secondReplyCall, replyChanDescriptor))
        }
      }
        .map { result ->
          when (result) {
            is HttpCall.HttpCallWithProgressResult.Success -> {
              SiteActions.PostResult.PostComplete(result.httpCall.replyResponse)
            }
            is HttpCall.HttpCallWithProgressResult.Progress -> {
              SiteActions.PostResult.UploadingProgress(result.fileIndex, result.totalFiles, result.percent)
            }
            is HttpCall.HttpCallWithProgressResult.Fail -> {
              SiteActions.PostResult.PostError(result.error)
            }
          }
        }
    }

    // The site knows who has sent the post by the cookies
    override suspend fun delete(deleteRequest: DeleteRequest): SiteActions.DeleteResult {
      return try {
        val deleteResponse = DeleteResponse()
        if (deleteRequest.imageOnly) {
          deleteResponse.errorMessage = getString(R.string.gigglegrid_delete_files_only_not_supported)
          return SiteActions.DeleteResult.DeleteComplete(deleteResponse)
        }

        deleteResponse.deleted = gigglegridSite.features.deletePost(deleteRequest.post.postDescriptor)

        SiteActions.DeleteResult.DeleteComplete(deleteResponse)
      } catch (error: IOException) {
        SiteActions.DeleteResult.DeleteError(error)
      }
    }

    override suspend fun <T : PostReportData> reportPost(postReportData: T): PostReportResult {
      if (postReportData !is PostReportData.Gigglegrid) {
        return PostReportResult.NotSupported
      }

      return try {
        gigglegridSite.features.report(postReportData.postDescriptor, postReportData.reason)
        PostReportResult.Success
      } catch (error: GigglegridPostingClient.ApiException) {
        if (error.isPassRequired) PostReportResult.AuthRequired else PostReportResult.Error(error.errorMessageOrClassName())
      } catch (error: IOException) {
        PostReportResult.Error(error.errorMessageOrClassName())
      }
    }

    override suspend fun archive(boardDescriptor: BoardDescriptor, page: Int?): ModularResult<NativeArchivePostList> {
      return ModularResult.Try { gigglegridSite.features.archive(boardDescriptor, page ?: 1) }
    }

    override suspend fun <T : SearchParams> search(searchParams: T): SearchResult {
      if (searchParams !is GigglegridSearchParams) {
        return SearchResult.Failure(SearchError.NotImplemented)
      }

      return try {
        gigglegridSite.features.search(searchParams)
      } catch (error: GigglegridPostingClient.ApiException) {
        if (error.isPassRequired) {
          SearchResult.Failure(SearchError.AuthRequired)
        } else {
          SearchResult.Failure(SearchError.SiteSpecificError(error.errorMessageOrClassName()))
        }
      }
    }

    // The page of the site inside the app has its own copy of them
    private fun clearWebViewCookies() {
      try {
        val url = gigglegridSite.currentDomain.toString()
        val cookieManager = CookieManager.getInstance()
        cookieManager.getCookie(url).orEmpty().split(';').forEach { cookie ->
          cookieManager.setCookie(url, "${cookie.substringBefore('=').trim()}=; Path=/; Secure; Max-Age=0")
        }
      } catch (error: AndroidRuntimeException) {
        Logger.e("GigglegridActions", "WebView is not installed", error)
      }
    }

    override fun clearPostingCookies() {
      gigglegridSite.settings.postingCookies.clearBlocking()
      clearWebViewCookies()
    }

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
      return SiteAuthentication.customCaptcha(SiteAuthentication.CustomCaptcha.FlowCaptcha(captchaFlow))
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
    fun isGigglegrid(siteDescriptor: SiteDescriptor): Boolean {
      return siteDescriptor.siteName == Boymoder.SITE_NAME || siteDescriptor.siteName == ChudWin.SITE_NAME
    }

    private const val MAX_FILES_PER_POST = 8
    private const val MAX_FILE_SIZE = 20L * 1024 * 1024
    private const val FAVICON_ASSET = "9b1ec7cf37ed5ddbd58802e75a15c63ceb3b1f0b8c9fe9fa2966dc5d39fa4242"
  }
}
