package com.github.k1rakishou.chan.ui.captcha.flow

import com.github.k1rakishou.chan.core.site.SiteActions
import com.github.k1rakishou.chan.core.site.http.ReplyResponse
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import java.io.IOException

/**
 * Is used instead of a captcha solution when the post was already sent by the user on the page of the site
 * */
object SitePostSolution {
  private const val POSTED_ON_SITE_PAGE = "posted_on_site_page"

  fun create(result: SitePostPage.Result, chanDescriptor: ChanDescriptor): CaptchaSolution {
    return CaptchaSolution.ChallengeWithSolution(
      uuid = POSTED_ON_SITE_PAGE,
      challenge = chanDescriptor.toString(),
      solution = "${result.threadNo}/${result.postNo}"
    )
  }

  fun isPostedOnSitePage(solution: CaptchaSolution?): Boolean {
    return solution is CaptchaSolution.ChallengeWithSolution && solution.uuid == POSTED_ON_SITE_PAGE
  }

  /**
   * @return null if some other post was sent, solutions are shared by the whole site
   * */
  fun parse(solution: CaptchaSolution?, chanDescriptor: ChanDescriptor): SitePostPage.Result? {
    if (solution !is CaptchaSolution.ChallengeWithSolution
      || !isPostedOnSitePage(solution)
      || solution.challenge != chanDescriptor.toString()
    ) {
      return null
    }

    return SitePostPage.Result(
      threadNo = solution.solution.substringBefore('/').toLongOrNull() ?: 0L,
      postNo = solution.solution.substringAfter('/').toLongOrNull() ?: 0L
    )
  }

  fun toPostResult(solution: CaptchaSolution?, chanDescriptor: ChanDescriptor): SiteActions.PostResult {
    val result = parse(solution, chanDescriptor)
      ?: return SiteActions.PostResult.PostError(IOException("This post was not sent yet, try again"))

    val replyResponse = ReplyResponse()
    replyResponse.siteDescriptor = chanDescriptor.siteDescriptor()
    replyResponse.boardCode = chanDescriptor.boardCode()
    replyResponse.threadNo = result.threadNo
    replyResponse.postNo = result.postNo
    replyResponse.pendingApproval = result.threadNo <= 0L
    replyResponse.posted = true
    return SiteActions.PostResult.PostComplete(replyResponse)
  }
}
