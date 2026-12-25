package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaFlow
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaUi
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor

/**
 * Gets the pass that is needed for posting. A pass is good for multiple posts, so most of the time there is nothing to
 * solve.
 * */
class GigglegridCaptchaFlow(private val site: BaseGigglegridSite) : CaptchaFlow {

  override suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution {
    val client = site.postingClient

    if (client.isPassRequired(isNewThread = chanDescriptor.isCatalogDescriptor())) {
      val captchaToken = client.captchaWidget()
        ?.let { widget -> ui.awaitWidgetToken(site.currentDomain.toString(), widget) }

      ui.showStatus(getString(R.string.flow_captcha_verifying))

      val challenge = client.startChallenge(captchaToken)
      val solutions = GigglegridPow.solve(challenge.seed, challenge.powParams)
      client.finishChallenge(challenge, solutions)
    }

    // The actual pass is in the cookies, this only tells the posting code that the captcha part is done
    return CaptchaSolution.SimpleTokenSolution(token = "gigglegrid_pass_is_ready")
  }
}
