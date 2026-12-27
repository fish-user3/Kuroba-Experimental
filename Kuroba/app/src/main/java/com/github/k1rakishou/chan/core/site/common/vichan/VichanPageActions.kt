package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.SiteAuthentication
import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostSolution
import com.github.k1rakishou.common.CookieBuilder
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.v2.parameters.ReplyMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * [VichanActions] for sites that only accept posts when the button of their page is tapped. The page is
 * opened in the captcha window, so the post is already there when [post] is called.
 * */
class VichanPageActions(
  site: CommonSite,
  private val postDrafts: VichanPostDrafts
) : VichanActions(site) {
  private val captchaFlow = PagePostFlow()

  override suspend fun post(replyChanDescriptor: ChanDescriptor, replyMode: ReplyMode): Flow<SiteActions.PostResult> {
    val solution = site.replyManager.readReply(replyChanDescriptor) { reply -> reply.captchaSolution }
    val postResult = SitePostSolution.toPostResult(solution, replyChanDescriptor)
    if (postResult is SiteActions.PostResult.PostComplete) {
      postDrafts.onPosted(replyChanDescriptor)
    }

    return flowOf(postResult)
  }

  override fun postAuthenticate(): SiteAuthentication {
    return SiteAuthentication.customCaptcha(SiteAuthentication.CustomCaptcha.FlowCaptcha(captchaFlow))
  }

  private inner class PagePostFlow : CaptchaFlow {
    override val onlyWhenSending: Boolean = true

    override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
      val url = requireNotNull(site.urlHandler.desktopUrl(chanDescriptor, null, null)).toHttpUrl()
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
        form = SitePostPage.Form.Vichan,
        chanDescriptor = chanDescriptor,
        fields = fields,
        replyManager = site.replyManager,
        formActions = draft.formActions,
        poll = draft.poll,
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
  }
}
