package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import okhttp3.HttpUrl
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException

/**
 * The post form of a vichan page: antispam fields and the captcha that has to be solved, see
 * https://github.com/vichan-devel/vichan/blob/master/templates/post_form.html
 * */
class VichanPostForm(
  val antispamFields: Map<String, String>,
  val captcha: Captcha
) {

  sealed interface Captcha {
    data object None : Captcha
    data class Text(val url: HttpUrl) : Captcha
    data class Widget(val widget: CaptchaWidget) : Captcha

    /**
     * The captcha of soyjak.st, it's only needed if [checkUrl] says so
     * */
    data class Image(val checkUrl: HttpUrl, val captchaUrl: HttpUrl, val hint: String) : Captcha
    data object Unsupported : Captcha
  }

  companion object {
    // load_captcha("/inc/captcha/entrypoint.php", "abcdefghijklmnopqrstuvwxyz")
    private val TEXT_CAPTCHA_REGEX = Regex("""load_captcha\(\s*["']([^"']+)["']\s*,\s*["']([^"']*)["']\s*\)""")

    private val WIDGETS = mapOf(
      ".h-captcha" to CaptchaWidget.Provider.HCaptcha,
      ".g-recaptcha" to CaptchaWidget.Provider.ReCaptcha,
      ".cf-turnstile" to CaptchaWidget.Provider.Turnstile
    )

    private const val IMAGE_CAPTCHA_SELECTOR = ".mccaptcha-container"
    private const val IMAGE_CAPTCHA_PATH = "/inc/mccaptcha/entrypoint.php?mode=captcha"

    // Those are either filled by us or only make sense when checked
    private val FIELDS_TO_IGNORE = setOf(
      "board", "thread", "name", "email", "subject", "body", "password", "spoiler", "json_response",
      "captcha_text", "captcha_cookie", "no_country"
    )
    private val TYPES_TO_IGNORE = setOf("file", "checkbox", "radio", "button", "reset", "image")

    fun parse(html: String, pageUrl: HttpUrl): VichanPostForm {
      val document = Jsoup.parse(html)
      val form = document.selectFirst("form[name=post]")
        ?: throw IOException("There is no post form on the page. The thread or the board might be locked.")

      val antispamFields = linkedMapOf<String, String>()
      form.select("input[name], textarea[name]").forEach { input ->
        val name = input.attr("name")
        if (name !in FIELDS_TO_IGNORE
          && input.attr("type").lowercase() !in TYPES_TO_IGNORE
          && input.closest(IMAGE_CAPTCHA_SELECTOR) == null
        ) {
          antispamFields[name] = input.`val`()
        }
      }

      return VichanPostForm(antispamFields, findCaptcha(document, form, pageUrl))
    }

    private fun findCaptcha(document: Document, form: Element, pageUrl: HttpUrl): Captcha {
      WIDGETS.forEach { (selector, provider) ->
        val siteKey = form.selectFirst(selector)?.attr("data-sitekey")
        if (!siteKey.isNullOrBlank()) {
          return Captcha.Widget(CaptchaWidget(provider, siteKey))
        }
      }

      val textCaptcha = form.select("script")
        .firstNotNullOfOrNull { script -> TEXT_CAPTCHA_REGEX.find(script.data()) }

      if (textCaptcha != null) {
        val (path, extra) = textCaptcha.destructured
        return Captcha.Text(
          resolveOnSite(pageUrl, path).newBuilder()
            .setQueryParameter("mode", "get")
            .setQueryParameter("extra", extra)
            .build()
        )
      }

      val imageCaptcha = form.selectFirst(IMAGE_CAPTCHA_SELECTOR)
      val checkUrl = document.selectFirst("script[src*=load-captcha][data-endpoint]")?.attr("data-endpoint")
      if (imageCaptcha != null && !checkUrl.isNullOrBlank()) {
        return Captcha.Image(
          checkUrl = resolveOnSite(pageUrl, checkUrl),
          captchaUrl = resolveOnSite(pageUrl, IMAGE_CAPTCHA_PATH),
          hint = imageCaptcha.selectFirst("p")?.text().orEmpty()
        )
      }

      if (form.selectFirst("[class*=captcha], [id*=captcha], [name*=captcha]") != null) {
        return Captcha.Unsupported
      }

      return Captcha.None
    }

    private fun resolveOnSite(pageUrl: HttpUrl, path: String): HttpUrl {
      return pageUrl.resolve(path)
        ?.takeIf { url -> url.host == pageUrl.host && url.scheme == pageUrl.scheme && url.port == pageUrl.port }
        ?: throw IOException("The site sent a bad captcha url")
    }
  }
}
