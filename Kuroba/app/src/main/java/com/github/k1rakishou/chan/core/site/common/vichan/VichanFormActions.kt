package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.MultipartHttpCall
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.http.limitedBodyString
import com.github.k1rakishou.chan.core.site.http.withoutRedirects
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import com.github.k1rakishou.common.ModularResult
import com.github.k1rakishou.common.suspendCall
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException

/**
 * [VichanActions] for sites that may have a captcha: looks at the actual post form of the site to find out which one.
 * */
open class VichanFormActions(site: CommonSite) : VichanActions(site) {
  private val captchaFlow = VichanCaptchaFlow()

  // handlePost() only needs to know where the site redirects to
  override fun followPostRedirects(): Boolean = false

  override fun postAuthenticate(): SiteAuthentication {
    return SiteAuthentication.customCaptcha(SiteAuthentication.CustomCaptcha.FlowCaptcha(captchaFlow))
  }

  override suspend fun prepare(
    call: MultipartHttpCall,
    replyChanDescriptor: ChanDescriptor,
    replyResponse: ReplyResponse
  ): ModularResult<Unit> {
    return ModularResult.Try {
      if (replyChanDescriptor is ChanDescriptor.ThreadDescriptor) {
        replyResponse.threadNo = replyChanDescriptor.threadNo
      }

      loadPostForm(replyChanDescriptor).antispamFields.forEach { (name, value) -> call.parameter(name, value) }
      call.parameter("json_response", "1")

      val solution = site.replyManager.readReply(replyChanDescriptor) { reply -> reply.captchaSolution }
      if (solution is CaptchaSolution.ChallengeWithSolution) {
        captchaParameters(solution).forEach { (name, value) -> call.parameter(name, value) }
      }
    }
  }

  override fun setupPost(replyChanDescriptor: ChanDescriptor, call: MultipartHttpCall): ModularResult<Unit> {
    return ModularResult.Try {
      // Adds everything including the first file
      super.setupPost(replyChanDescriptor, call).unwrap()

      site.replyManager.readReply(replyChanDescriptor) { reply ->
        if (reply.filesCount() <= 1) {
          return@readReply
        }

        var firstHasSpoiler = false
        var othersHaveSpoiler = false

        reply.iterateFilesOrThrowIfEmpty { fileIndex, replyFile ->
          val replyFileMeta = replyFile.getReplyFileMeta().unwrap()

          if (fileIndex == 0) {
            firstHasSpoiler = replyFileMeta.spoiler
          } else {
            othersHaveSpoiler = othersHaveSpoiler || replyFileMeta.spoiler
            call.fileParameter("file${fileIndex + 1}", replyFileMeta.fileName, replyFile.fileOnDisk)
          }
        }

        // There is only one flag for all files. It has already been added if the first file is a spoiler.
        if (othersHaveSpoiler && !firstHasSpoiler) {
          call.parameter("spoiler", "on")
        }
      }
    }
  }

  override fun handlePost(replyResponse: ReplyResponse, response: Response, result: String) {
    val requestUrl = response.request.url
    val redirectUrl = response.header("Location")
      ?.let { location -> requestUrl.resolve(location) }
      ?.takeIf { url -> url.host == requestUrl.host }

    parseReplyResponse(redirectUrl ?: requestUrl, result, replyResponse)
  }

  private suspend fun loadPostForm(chanDescriptor: ChanDescriptor): VichanPostForm {
    val url = requireNotNull(site.urlHandler.desktopUrl(chanDescriptor, null, null)).toHttpUrl()
    return withContext(Dispatchers.IO) { VichanPostForm.parse(load(url), url) }
  }

  private suspend fun load(url: HttpUrl): String {
    return withContext(Dispatchers.IO) {
      val okHttpClient = site.proxiedOkHttpClient.okHttpClient().withoutRedirects()
      var currentUrl = url

      repeat(MAX_REDIRECTS) {
        val requestBuilder = Request.Builder().url(currentUrl)
        site.requestModifier.modifyGenericRequest(site, requestBuilder)

        okHttpClient.suspendCall(requestBuilder.build()).use { response ->
          if (response.isSuccessful) {
            return@withContext response.limitedBodyString()
          }

          // The cookies must not end up on some other host
          currentUrl = response.header("Location")
            ?.takeIf { response.isRedirect }
            ?.let { location -> currentUrl.resolve(location) }
            ?.takeIf { newUrl -> newUrl.host == url.host && newUrl.scheme == url.scheme }
            ?: throw IOException("Bad response from the site (${response.code})")
        }
      }

      throw IOException("Too many redirects")
    }
  }

  private inner class VichanCaptchaFlow : CaptchaFlow {
    override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
      return when (val captcha = loadPostForm(chanDescriptor).captcha) {
        VichanPostForm.Captcha.None -> CaptchaSolution.SimpleTokenSolution("no_captcha")
        VichanPostForm.Captcha.Unsupported -> {
          throw IOException("The site uses a captcha that the app doesn't support, use a browser to post")
        }
        is VichanPostForm.Captcha.Widget -> {
          val token = ui.awaitWidgetToken(site.currentDomain.toString(), captcha.widget)
          CaptchaSolution.ChallengeWithSolution(captcha.widget.provider.responseField, "", token)
        }
        is VichanPostForm.Captcha.Text -> {
          val json = withContext(Dispatchers.IO) { parseJsonObject(load(captcha.url)) }
          val cookie = json?.string("cookie")
          val html = json?.string("captchahtml")
          if (cookie == null || html == null) {
            throw IOException("The site didn't send the captcha")
          }

          CaptchaSolution.ChallengeWithSolution(TEXT_CAPTCHA_FIELD, cookie, ui.awaitText(html))
        }
      }
    }
  }

  companion object {
    private const val MAX_REDIRECTS = 3
    private const val TEXT_CAPTCHA_FIELD = "captcha_text"
    private val THREAD_NO_REGEX = Regex("/(?:res|thread)/(\\d+)")
    private val POST_NO_REGEX = Regex("#q?(\\d+)$")

    internal fun captchaParameters(solution: CaptchaSolution.ChallengeWithSolution): Map<String, String> {
      if (solution.uuid == TEXT_CAPTCHA_FIELD) {
        return mapOf(TEXT_CAPTCHA_FIELD to solution.solution, "captcha_cookie" to solution.challenge)
      }

      if (CaptchaWidget.Provider.entries.none { provider -> provider.responseField == solution.uuid }) {
        // Not our captcha
        return emptyMap()
      }

      return mapOf(solution.uuid to solution.solution)
    }

    /**
     * The url (where the site redirects to) is used in case the site ignores "json_response".
     * */
    internal fun parseReplyResponse(url: HttpUrl, result: String, replyResponse: ReplyResponse) {
      val json = parseJsonObject(result)

      val error = json?.string("error")
        ?: if (json == null) Jsoup.parse(result).takeIf { it.title().contains("Error") }?.selectFirst("h2")?.text() else null

      if (error != null) {
        val errorText = Jsoup.parse(error).text()
        replyResponse.errorMessage = errorText
        replyResponse.requireAuthentication = errorText.contains("captcha", ignoreCase = true)
          || errorText.contains("mistyped the verification", ignoreCase = true)
        return
      }

      if (json?.has("banned") == true) {
        replyResponse.banInfo = ReplyResponse.BanInfo.Banned
        return
      }

      val redirect = json?.string("redirect") ?: url.toString()
      val postNo = json?.string("id")?.toLongOrNull()
        ?: POST_NO_REGEX.find(redirect)?.groupValues?.get(1)?.toLongOrNull()
      // There is no thread in the redirect when the site returns the user to the index after posting
      val threadNo = THREAD_NO_REGEX.find(redirect)?.groupValues?.get(1)?.toLongOrNull()

      if (postNo == null && threadNo == null) {
        replyResponse.errorMessage = "Couldn't understand the response of the site. The post may or may not have been sent."
        return
      }

      replyResponse.threadNo = threadNo ?: replyResponse.threadNo.takeIf { it > 0L } ?: postNo!!
      replyResponse.postNo = postNo ?: threadNo!!
      replyResponse.posted = true
    }

    private fun parseJsonObject(text: String): JsonObject? {
      return try {
        JsonParser.parseString(text).takeIf { element -> element.isJsonObject }?.asJsonObject
      } catch (ignored: Throwable) {
        null
      }
    }

    private fun JsonObject.string(name: String): String? {
      return get(name)?.takeIf { element -> element.isJsonPrimitive }?.asString
    }
  }
}
