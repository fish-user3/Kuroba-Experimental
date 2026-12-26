package com.github.k1rakishou.chan.ui.captcha.flow

import com.github.k1rakishou.chan.ui.captcha.CaptchaSolution
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor

/**
 * For sites where the kind of the captcha (or whether there is any) is only known after asking the site.
 * */
interface CaptchaFlow {
  /**
   * The site is only asked about the captcha when sending a post, so there is nothing that can be solved in advance or
   * skipped.
   * */
  val onlyWhenSending: Boolean
    get() = false

  /**
   * @return the page that will be needed for sending the post or null
   * */
  fun pageToPreload(chanDescriptor: ChanDescriptor): SitePagePreloader.Request? = null

  /**
   * Is called before opening the captcha window.
   * @return null if the window is needed
   * */
  suspend fun solveWithoutWindow(chanDescriptor: ChanDescriptor): CaptchaSolution? = null

  /**
   * Called every time the captcha window is opened. The window is closed once this returns, thrown errors are shown to
   * the user who can then try again.
   * */
  suspend fun solve(chanDescriptor: ChanDescriptor, ui: CaptchaUi): CaptchaSolution
}

interface CaptchaUi {
  fun showStatus(text: String)

  /**
   * Shows hCaptcha/reCaptcha/Turnstile and waits until the user solves it.
   * @param siteUrl the page the captcha provider thinks it is opened on
   * */
  suspend fun awaitWidgetToken(siteUrl: String, widget: CaptchaWidget): String

  /**
   * Shows a captcha made of html (no scripts, no network) and waits until the user enters the text.
   * */
  suspend fun awaitText(captchaHtml: String): String

  /**
   * @return null if the user wants another captcha
   * */
  suspend fun awaitImageCaptcha(captcha: ImageCaptcha): ImageCaptcha.Answer?

  /**
   * Shows the actual page of the site with the post form already filled and waits until the user sends the post.
   * */
  suspend fun awaitPostOnSitePage(page: SitePostPage): SitePostPage.Result
}

/**
 * @param message is shown above the image, may be empty
 * */
class ImageCaptcha(val base64Image: String, val message: String) {
  /**
   * @param x where the image was tapped, in pixels of the image. Null if it wasn't.
   * */
  data class Answer(val text: String, val x: Int?, val y: Int?)
}

data class CaptchaWidget(val provider: Provider, val siteKey: String) {
  init {
    // It is going to be inserted into a html page
    require(SITE_KEY_REGEX.matches(siteKey)) { "The site sent a bad captcha site key" }
  }

  enum class Provider(
    val scriptUrl: String,
    val hosts: String,
    val jsObject: String,
    val responseField: String
  ) {
    HCaptcha(
      scriptUrl = "https://js.hcaptcha.com/1/api.js",
      hosts = "https://hcaptcha.com https://*.hcaptcha.com",
      jsObject = "hcaptcha",
      responseField = "h-captcha-response"
    ),
    ReCaptcha(
      scriptUrl = "https://www.google.com/recaptcha/api.js",
      hosts = "https://www.google.com/recaptcha/ https://www.gstatic.com/recaptcha/",
      jsObject = "grecaptcha",
      responseField = "g-recaptcha-response"
    ),
    Turnstile(
      scriptUrl = "https://challenges.cloudflare.com/turnstile/v0/api.js",
      hosts = "https://challenges.cloudflare.com",
      jsObject = "turnstile",
      responseField = "cf-turnstile-response"
    )
  }

  companion object {
    private val SITE_KEY_REGEX = Regex("[A-Za-z0-9_-]{1,64}")
  }
}
