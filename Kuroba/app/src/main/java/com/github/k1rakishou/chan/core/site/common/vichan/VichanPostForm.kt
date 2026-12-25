package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import okhttp3.HttpUrl
import org.jsoup.Jsoup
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

    // Those are either filled by us or only make sense when checked
    private val FIELDS_TO_IGNORE = setOf(
      "board", "thread", "name", "email", "subject", "body", "password", "spoiler", "json_response",
      "captcha_text", "captcha_cookie", "no_country"
    )
    private val TYPES_TO_IGNORE = setOf("file", "checkbox", "radio", "button", "reset", "image")

    fun parse(html: String, pageUrl: HttpUrl): VichanPostForm {
      val form = Jsoup.parse(html).selectFirst("form[name=post]")
        ?: throw IOException("There is no post form on the page. The thread or the board might be locked.")

      val antispamFields = linkedMapOf<String, String>()
      form.select("input[name], textarea[name]").forEach { input ->
        val name = input.attr("name")
        if (name !in FIELDS_TO_IGNORE && input.attr("type").lowercase() !in TYPES_TO_IGNORE) {
          antispamFields[name] = input.`val`()
        }
      }

      return VichanPostForm(antispamFields, findCaptcha(form, pageUrl))
    }

    private fun findCaptcha(form: Element, pageUrl: HttpUrl): Captcha {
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
        val url = pageUrl.resolve(path)
        if (url == null || url.host != pageUrl.host || url.scheme != pageUrl.scheme) {
          throw IOException("The site sent a bad captcha url")
        }

        return Captcha.Text(
          url.newBuilder()
            .setQueryParameter("mode", "get")
            .setQueryParameter("extra", extra)
            .build()
        )
      }

      if (form.selectFirst("[class*=captcha], [id*=captcha], [name*=captcha]") != null) {
        return Captcha.Unsupported
      }

      return Captcha.None
    }
  }
}
