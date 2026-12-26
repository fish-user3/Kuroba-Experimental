package com.github.k1rakishou.chan.core.site.sites.chan4

import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.ui.captcha.flow.SitePageSender
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostSolution
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * The post is sent with the real page of 4chan. The page does more than [Chan4ReplyCall] (scripts, an additional captcha
 * for new visitors), so 4chan may accept posts from ip ranges that are blocked otherwise. The page is not shown when the
 * captcha was solved in the app, see [sendInBackground].
 * */
class Chan4PagePostFlow(
  private val chan4: Chan4
) : CaptchaFlow {
  override val onlyWhenSending: Boolean
    get() = true

  override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
    val page = createPage(chanDescriptor, captcha = null)
    chan4.chan4Settings.sendPostingCookieToWebView()

    val result = ui.awaitPostOnSitePage(page)
    chan4.chan4Settings.storePostingCookieOfWebView()
    return SitePostSolution.create(result, chanDescriptor)
  }

  suspend fun sendInBackground(
    chanDescriptor: ChanDescriptor,
    solution: CaptchaSolution.ChallengeWithSolution
  ): SitePageSender.Result {
    val captcha = SitePostPage.Captcha(mapOf("t-challenge" to solution.challenge, "t-response" to solution.solution))
    val page = createPage(chanDescriptor, captcha)
    chan4.chan4Settings.sendPostingCookieToWebView()

    val result = SitePageSender.send(page, chan4.dependencies.appConstants.userAgentMightBeOverridden)
    chan4.chan4Settings.storePostingCookieOfWebView()
    return result
  }

  private suspend fun createPage(chanDescriptor: ChanDescriptor, captcha: SitePostPage.Captcha?): SitePostPage {
    val boardCode = chanDescriptor.boardCode()
    val lastUsedFlag = chan4.dependencies.boardFlagInfoRepository.getLastUsedFlagKey(chanDescriptor.boardDescriptor())
    val fields = chan4.replyManager.readReply(chanDescriptor) { reply ->
      linkedMapOf(
        "name" to reply.postName,
        "email" to reply.options,
        "sub" to reply.subject,
        "com" to reply.comment,
        "flag" to reply.flag.ifEmpty { lastUsedFlag.orEmpty() }
      )
    }

    return SitePostPage.create(
      url = chan4.urlHandler.desktopUrl(chanDescriptor, null, null)!!.toHttpUrl(),
      form = SitePostPage.Form(
        text = "com",
        thread = "resto",
        board = null,
        url = "https://sys.4chan.org/$boardCode/post".toHttpUrl()
      ),
      chanDescriptor = chanDescriptor,
      fields = fields,
      replyManager = chan4.replyManager,
      captcha = captcha
    )
  }
}
