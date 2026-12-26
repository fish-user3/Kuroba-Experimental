package com.github.k1rakishou.chan.core.site.common.vichan

import android.os.SystemClock
import android.webkit.CookieManager
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.core.site.SiteRequestModifier
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.common.MultipartHttpCall
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.core.site.http.limitedBodyString
import com.github.k1rakishou.chan.core.site.http.withoutRedirects
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import com.github.k1rakishou.chan.ui.captcha.flow.ImageCaptcha
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostForm
import com.github.k1rakishou.chan.ui.captcha.flow.SitePagePreloader
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostSolution
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.CookieBuilder
import com.github.k1rakishou.common.ModularResult
import com.github.k1rakishou.common.addOrReplaceCookieHeader
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.common.suspendCall
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.v2.parameters.ReplyMode
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/**
 * [VichanActions] for sites that may have a captcha: looks at the actual post form of the site to find out which one.
 * The page of the site is only opened when the post can't be sent without it, for example when CloudFlare wants to check
 * the browser.
 * @param sentByOwnButton the site only accepts posts when the user has pressed the button of its page, so the page is
 * always used
 * */
open class VichanFormActions(
  site: CommonSite,
  private val postDrafts: VichanPostDrafts,
  private val sentByOwnButton: Boolean = false
) : VichanActions(site) {
  private val captchaFlow = VichanCaptchaFlow()

  // The antispam fields are for one post
  private val loadedForms = ConcurrentHashMap<ChanDescriptor, LoadedForm>()

  // What the site has said about posts that were not accepted because of the captcha
  private val captchaRequests = ConcurrentHashMap<ChanDescriptor, CaptchaRequest>()

  // Posts that the site could have received
  private val postsBeingSent = ConcurrentHashMap.newKeySet<ChanDescriptor>()

  override suspend fun post(replyChanDescriptor: ChanDescriptor, replyMode: ReplyMode): Flow<SiteActions.PostResult> {
    val solution = site.replyManager.readReply(replyChanDescriptor) { reply -> reply.captchaSolution }
    if (SitePostSolution.isPostedOnSitePage(solution)) {
      val postResult = SitePostSolution.toPostResult(solution, replyChanDescriptor)
      if (postResult is SiteActions.PostResult.PostComplete) {
        postDrafts.onPosted(replyChanDescriptor)
      }
      return flowOf(postResult)
    }

    postsBeingSent.remove(replyChanDescriptor)
    return super.post(replyChanDescriptor, replyMode)
      .map { postResult -> onPostResult(replyChanDescriptor, postResult) }
  }

  private fun onPostResult(
    chanDescriptor: ChanDescriptor,
    postResult: SiteActions.PostResult
  ): SiteActions.PostResult {
    when (postResult) {
      is SiteActions.PostResult.UploadingProgress -> return postResult
      is SiteActions.PostResult.PostError -> {
        val wasSent = postsBeingSent.remove(chanDescriptor)
        val error = postResult.error
        if (!wasSent || error !is IOException || error is UnknownHostException || error is ConnectException) {
          return postResult
        }

        // It must not be sent again without the user knowing
        val message = getString(R.string.flow_captcha_no_answer) + "\n\n" + error.errorMessageOrClassName()
        return SiteActions.PostResult.PostError(IOException(message, error))
      }
      is SiteActions.PostResult.PostComplete -> {
        postsBeingSent.remove(chanDescriptor)

        val replyResponse = postResult.replyResponse
        if (replyResponse.posted) {
          postDrafts.onPosted(chanDescriptor)
        } else if (replyResponse.requireAuthentication) {
          if (replyResponse.additionalResponseData == ReplyResponse.AdditionalResponseData.NoOp) {
            replyResponse.additionalResponseData = ReplyResponse.AdditionalResponseData.CaptchaNeeded
          }
          captchaRequests[chanDescriptor] = CaptchaRequest(
            message = replyResponse.errorMessageShort?.toString().orEmpty(),
            onSitePage = replyResponse.additionalResponseData == ReplyResponse.AdditionalResponseData.SitePageNeeded
          )
        }

        return postResult
      }
    }
  }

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

      val form = takePostForm(replyChanDescriptor)
      val solution = site.replyManager.readReply(replyChanDescriptor) { reply -> reply.captchaSolution }
      val draft = postDrafts.get(replyChanDescriptor).value
      postParameters(form, solution, draft, isNewThread = replyChanDescriptor is ChanDescriptor.CatalogDescriptor)
        .forEach { (name, value) -> call.parameter(name, value) }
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

      postsBeingSent += replyChanDescriptor
    }
  }

  override fun modifyPostRequest(replyChanDescriptor: ChanDescriptor, requestBuilder: Request.Builder) {
    val pageUrl = pageUrl(replyChanDescriptor)
    // The url of the board is redirected to the one with the slash
    val referer = if (replyChanDescriptor is ChanDescriptor.CatalogDescriptor) "$pageUrl/" else pageUrl.toString()
    requestBuilder.header("Referer", referer)
    setupRequest(pageUrl, requestBuilder)
  }

  override fun handlePost(replyResponse: ReplyResponse, response: Response, result: String) {
    keepCookies(response)

    if (isCheckedByCloudFlare(response) || response.code == HTTP_CAPTCHA_PAGE_NEEDED) {
      replyResponse.requireAuthentication = true
      replyResponse.additionalResponseData = ReplyResponse.AdditionalResponseData.SitePageNeeded
      return
    }

    val requestUrl = response.request.url
    val redirectUrl = response.header("Location")
      ?.let { location -> requestUrl.resolve(location) }
      ?.takeIf { url -> url.host == requestUrl.host }

    parseReplyResponse(redirectUrl ?: requestUrl, result, replyResponse)
  }

  private fun pageUrl(chanDescriptor: ChanDescriptor): HttpUrl {
    return requireNotNull(site.urlHandler.desktopUrl(chanDescriptor, null, null)).toHttpUrl()
  }

  /**
   * It's loaded once for every post, just like in a browser
   * */
  private suspend fun getPostForm(chanDescriptor: ChanDescriptor): VichanPostForm {
    loadedForms[chanDescriptor]
      ?.takeIf { loaded -> SystemClock.elapsedRealtime() - loaded.time < FORM_LIFETIME_MS }
      ?.let { loaded -> return loaded.form }

    val url = pageUrl(chanDescriptor)
    val form = withContext(Dispatchers.IO) { VichanPostForm.parse(load(url), url) }
    loadedForms[chanDescriptor] = LoadedForm(form, SystemClock.elapsedRealtime())
    return form
  }

  private suspend fun takePostForm(chanDescriptor: ChanDescriptor): VichanPostForm {
    return getPostForm(chanDescriptor).also { loadedForms.remove(chanDescriptor) }
  }

  private suspend fun load(url: HttpUrl): String {
    return withContext(Dispatchers.IO) {
      var currentUrl = url

      repeat(MAX_REDIRECTS) {
        request(currentUrl).use { response ->
          if (response.isSuccessful) {
            return@withContext response.limitedBodyString(MAX_PAGE_SIZE)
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

  /**
   * @throws SitePageNeededException if CloudFlare wants to check the browser
   * */
  private suspend fun request(url: HttpUrl): Response {
    val requestBuilder = Request.Builder().url(url)
    site.requestModifier.modifyGenericRequest(site, requestBuilder)
    setupRequest(url, requestBuilder)

    val response = site.proxiedOkHttpClient.okHttpClient().withoutRedirects().suspendCall(requestBuilder.build())
    keepCookies(response)
    if (isCheckedByCloudFlare(response)) {
      response.close()
      throw SitePageNeededException()
    }

    return response
  }

  /**
   * The page of the site may have been used before, so the site has to see the same visitor.
   * The cookies of CloudFlare are managed by [SiteRequestModifier].
   * */
  private fun setupRequest(url: HttpUrl, requestBuilder: Request.Builder) {
    // The check is done on the page where the post is sent, not in a window of its own
    requestBuilder.tag(
      CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors::class.java,
      CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors
    )

    val cookies = siteCookies(webViewCookies()?.getCookie(url.toString()))
    if (cookies.isNotEmpty()) {
      requestBuilder.addOrReplaceCookieHeader(cookies)
    }
  }

  private fun keepCookies(response: Response) {
    val url = response.request.url
    if (url.host != site.currentDomain.host) {
      return
    }

    response.headers("Set-Cookie")
      .filter { cookie -> cookie.substringBefore('=').trim() !in CloudFlareInterceptor.EXPECTED_CLOUDFLARE_COOKIES }
      .forEach { cookie -> webViewCookies()?.setCookie(url.toString(), cookie) }
  }

  // Throws when WebView is not installed or is being updated
  private fun webViewCookies(): CookieManager? {
    return try {
      CookieManager.getInstance()
    } catch (error: RuntimeException) {
      Logger.e(TAG, "WebView is not available", error)
      null
    }
  }

  private class LoadedForm(val form: VichanPostForm, val time: Long)

  private class CaptchaRequest(val message: String, val onSitePage: Boolean)

  private class SitePageNeededException : IOException("CloudFlare wants to check the browser")

  private inner class VichanCaptchaFlow : CaptchaFlow {
    override val onlyWhenSending: Boolean
      get() = true

    private suspend fun postOnSitePage(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
      val url = pageUrl(chanDescriptor)
      val draft = postDrafts.get(chanDescriptor).value
      val fields = site.replyManager.readReply(chanDescriptor) { reply ->
        linkedMapOf(
          "name" to reply.postName,
          "email" to reply.options,
          "subject" to reply.subject,
          "body" to reply.comment,
          "embed" to draft.embedUrl
        )
      }

      val page = SitePostPage.create(
        url = url,
        form = if (sentByOwnButton) SitePostPage.Form.VichanWithOwnButton else SitePostPage.Form.Vichan,
        chanDescriptor = chanDescriptor,
        fields = fields,
        replyManager = site.replyManager,
        formActions = draft.formActions,
        checkboxes = if (chanDescriptor is ChanDescriptor.CatalogDescriptor) draft.threadOptions else emptySet(),
        cookies = site.requestModifier.getCloudFlareCookies(url),
        onCookies = { cookies -> storeCloudFlareCookies(url, cookies) }
      )

      return SitePostSolution.create(ui.awaitPostOnSitePage(page), chanDescriptor)
    }

    private fun storeCloudFlareCookies(url: HttpUrl, cookies: String) {
      val cookieBuilder = CookieBuilder(cookies)
      cookieBuilder.retainAllIn(CloudFlareInterceptor.EXPECTED_CLOUDFLARE_COOKIES)

      val cloudFlareCookies = cookieBuilder.build()
      // okhttp refuses to send anything else
      if (cloudFlareCookies.isNotEmpty() && cloudFlareCookies.all { char -> char in ' '..'~' }) {
        site.requestModifier.storeCloudFlareCookies(url, cloudFlareCookies)
      }
    }

    override fun pageToPreload(chanDescriptor: ChanDescriptor): SitePagePreloader.Request? {
      if (!sentByOwnButton) {
        return null
      }

      val url = pageUrl(chanDescriptor)
      return SitePagePreloader.Request(url, site.requestModifier.getCloudFlareCookies(url))
    }

    override suspend fun solveWithoutWindow(chanDescriptor: ChanDescriptor): CaptchaSolution? {
      if (sentByOwnButton) {
        return null
      }
      if (captchaRequests.containsKey(chanDescriptor) || postDrafts.get(chanDescriptor).value.withPoll) {
        return null
      }

      return try {
        val captcha = getPostForm(chanDescriptor).captcha
        val isCaptchaNeeded = when (captcha) {
          VichanPostForm.Captcha.None -> false
          is VichanPostForm.Captcha.Image -> isCaptchaNeeded(captcha)
          else -> true
        }
        if (isCaptchaNeeded && captcha is VichanPostForm.Captcha.Image) {
          // Don't ask the site again when the window is opened
          captchaRequests[chanDescriptor] = CaptchaRequest(message = "", onSitePage = false)
        }

        if (isCaptchaNeeded) null else NO_CAPTCHA
      } catch (error: SitePageNeededException) {
        Logger.d(TAG, "solveWithoutWindow($chanDescriptor) ${error.message}")
        captchaRequests[chanDescriptor] = CaptchaRequest(message = "", onSitePage = true)
        null
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        // The window tries it again and shows the error
        Logger.e(TAG, "solveWithoutWindow($chanDescriptor) error", error)
        null
      }
    }

    override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
      val captchaRequest = captchaRequests.remove(chanDescriptor)
      if (sentByOwnButton || captchaRequest?.onSitePage == true || postDrafts.get(chanDescriptor).value.withPoll) {
        return postOnSitePage(chanDescriptor, ui)
      }

      return try {
        solveCaptcha(chanDescriptor, captchaRequest, ui)
      } catch (error: SitePageNeededException) {
        Logger.d(TAG, "solve($chanDescriptor) ${error.message}")
        postOnSitePage(chanDescriptor, ui)
      }
    }

    private suspend fun isCaptchaNeeded(captcha: VichanPostForm.Captcha.Image): Boolean {
      // Closing the response also uses the network
      return withContext(Dispatchers.IO) {
        request(captcha.checkUrl).use { response ->
          when {
            response.code == HTTP_UNAUTHORIZED -> true
            response.isSuccessful -> false
            else -> throw IOException("Bad response from the site (${response.code})")
          }
        }
      }
    }

    private suspend fun solveImageCaptcha(
      captcha: VichanPostForm.Captcha.Image,
      siteMessage: String,
      ui: CaptchaUi
    ): CaptchaSolution {
      val siteText = listOf(SitePostForm.cleanError(siteMessage), SitePostForm.cleanError(captcha.hint))
        .filter { text -> text.isNotEmpty() }
        .joinToString(separator = "\n")
      // It must not look like the app wants something from the user
      val message = if (siteText.isEmpty()) "" else getString(R.string.flow_captcha_site_says, siteText)

      while (true) {
        ui.showStatus(getString(R.string.flow_captcha_loading))

        val json = withContext(Dispatchers.IO) { parseJsonObject(load(captcha.captchaUrl)) }
        val image = json?.string("base64Image")?.substringAfter("base64,")
        val guid = json?.string("guid")
        if (image.isNullOrEmpty() || guid.isNullOrEmpty()) {
          throw IOException("The site didn't send the captcha")
        }

        val answer = ui.awaitImageCaptcha(ImageCaptcha(image, message))
          ?: continue
        return imageCaptchaSolution(guid, answer)
      }
    }

    private suspend fun solveCaptcha(
      chanDescriptor: ChanDescriptor,
      captchaRequest: CaptchaRequest?,
      ui: CaptchaUi
    ): CaptchaSolution {
      return when (val captcha = getPostForm(chanDescriptor).captcha) {
        // The site wants something that is not in the form when the post was not accepted without a captcha
        VichanPostForm.Captcha.None -> if (captchaRequest == null) NO_CAPTCHA else postOnSitePage(chanDescriptor, ui)
        VichanPostForm.Captcha.Unsupported -> postOnSitePage(chanDescriptor, ui)
        is VichanPostForm.Captcha.Image -> {
          if (captchaRequest == null && !isCaptchaNeeded(captcha)) {
            NO_CAPTCHA
          } else {
            solveImageCaptcha(captcha, captchaRequest?.message.orEmpty(), ui)
          }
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
    private const val TAG = "VichanFormActions"
    private const val MAX_REDIRECTS = 3
    private const val MAX_PAGE_SIZE = 16L * 1024 * 1024
    private const val FORM_LIFETIME_MS = 5L * 60 * 1000
    private const val HTTP_UNAUTHORIZED = 401

    // "Please solve the captcha before posting", there is a link to another page in the message of the site
    private const val HTTP_CAPTCHA_PAGE_NEEDED = 405
    private const val IMAGE_CAPTCHA = "mccaptcha"
    private val NO_CAPTCHA = CaptchaSolution.SimpleTokenSolution("no_captcha")
    private const val TEXT_CAPTCHA_FIELD = "captcha_text"
    private val THREAD_NO_REGEX = Regex("/(?:res|thread)/(\\d+)")
    private val POST_NO_REGEX = Regex("#q?(\\d+)$")

    internal fun isCheckedByCloudFlare(response: Response): Boolean {
      return response.header("cf-mitigated") == "challenge"
    }

    internal fun siteCookies(cookies: String?): String {
      return cookies.orEmpty()
        .split(';')
        .map { cookie -> cookie.trim() }
        .filter { cookie -> cookie.substringBefore('=') !in CloudFlareInterceptor.EXPECTED_CLOUDFLARE_COOKIES }
        // okhttp refuses to send anything else
        .filter { cookie -> cookie.contains('=') && cookie.all { char -> char in ' '..'~' } }
        .joinToString(separator = "; ")
    }

    internal fun imageCaptchaSolution(guid: String, answer: ImageCaptcha.Answer): CaptchaSolution {
      val challenge = listOf(answer.x ?: "", answer.y ?: "", guid).joinToString(separator = ",")
      return CaptchaSolution.ChallengeWithSolution(IMAGE_CAPTCHA, challenge, answer.text)
    }

    /**
     * Everything that [VichanActions.setupPost] doesn't add
     * */
    internal fun postParameters(
      form: VichanPostForm,
      solution: CaptchaSolution?,
      draft: VichanPostDraft,
      isNewThread: Boolean
    ): Map<String, String> {
      val parameters = LinkedHashMap(form.antispamFields)
      parameters["json_response"] = "1"
      if (draft.embedUrl.isNotEmpty()) {
        parameters["embed"] = draft.embedUrl
      }
      if (isNewThread) {
        draft.threadOptions.forEach { option -> parameters[option] = "on" }
      }
      if (form.captcha is VichanPostForm.Captcha.Image) {
        // A browser sends them even if there is no captcha
        listOf("captcha_text", "x", "y", "guid").forEach { name -> parameters[name] = "" }
      }
      if (solution is CaptchaSolution.ChallengeWithSolution) {
        parameters += captchaParameters(solution)
      }

      return parameters
    }

    internal fun captchaParameters(solution: CaptchaSolution.ChallengeWithSolution): Map<String, String> {
      if (solution.uuid == IMAGE_CAPTCHA) {
        val (x, y, guid) = solution.challenge.split(",", limit = 3)
        return mapOf(TEXT_CAPTCHA_FIELD to solution.solution, "x" to x, "y" to y, "guid" to guid)
      }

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
