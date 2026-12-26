package com.github.k1rakishou.chan.core.site.sites.chan4

import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.chan.ui.captcha.flow.SitePostSolution
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * The post is sent with the real page of 4chan. The page does more than [Chan4ReplyCall] (scripts, an additional captcha
 * for new visitors), so 4chan may accept posts from ip ranges that are blocked otherwise.
 * */
class Chan4PagePostFlow(
  private val chan4: Chan4
) : CaptchaFlow {
  override val onlyWhenSending: Boolean
    get() = true

  override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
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

    val page = SitePostPage.create(
      url = chan4.urlHandler.desktopUrl(chanDescriptor, null, null)!!.toHttpUrl(),
      form = SitePostPage.Form(
        text = "com",
        thread = "resto",
        board = null,
        url = "https://sys.4chan.org/$boardCode/post".toHttpUrl()
      ),
      chanDescriptor = chanDescriptor,
      fields = fields,
      replyManager = chan4.replyManager
    )

    return SitePostSolution.create(ui.awaitPostOnSitePage(page), chanDescriptor)
  }
}
