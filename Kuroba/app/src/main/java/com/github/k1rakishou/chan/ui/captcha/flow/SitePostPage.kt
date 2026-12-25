package com.github.k1rakishou.chan.ui.captcha.flow

import com.google.gson.Gson
import okhttp3.HttpUrl
import java.io.File

/**
 * @param fields values for the inputs of the post form
 * @param cookies are only added when WebView doesn't have a CloudFlare cookie of its own
 * @param onCookies called with all cookies of the page every time it is loaded
 * */
class SitePostPage(
  val url: HttpUrl,
  val boardCode: String,
  val threadNo: Long,
  val fields: Map<String, String>,
  val files: List<PostFile>,
  val spoiler: Boolean,
  val cookies: String?,
  val onCookies: (String) -> Unit
) {
  class PostFile(val name: String, val file: File)

  /**
   * Both are 0 when not known
   * */
  data class Result(val threadNo: Long, val postNo: Long)

  /**
   * Vichan redirects to the new post after posting: "/soy/thread/123.html#456"
   * */
  fun parsePostedUrl(url: HttpUrl): Result? {
    if (url.pathSegments.firstOrNull() != boardCode) {
      return null
    }

    val postedThreadNo = POSTED_URL_REGEX.find(url.encodedPath)?.groupValues?.get(1)?.toLongOrNull()
      ?.takeIf { no -> no > 0L && (threadNo <= 0L || threadNo == no) }
      ?: return null
    return Result(postedThreadNo, url.fragment?.toLongOrNull() ?: 0L)
  }

  companion object {
    private const val MAX_FILE_NAME_BYTES = 200
    private const val MAX_EXTENSION_LENGTH = 10
    private val POSTED_URL_REGEX = Regex("/(?:res|thread)/(\\d+)[^/]*$")
    private val gson = Gson()

    // Set by the script below once the site says that the post was accepted (the page is not reloaded in that case)
    const val POSTED_NO_SCRIPT = "String(window.__kurobaPostedNo || '')"

    // Only the form is shown until this is called
    const val TOGGLE_WHOLE_PAGE_SCRIPT = "document.documentElement.classList.toggle('kuroba-form-only')"

    private val FORM_ONLY_CSS = """
      html.kuroba-form-only .kuroba-hidden { display: none !important; }
      html.kuroba-form-only body { margin: 0 !important; padding: 8px !important; }
      html.kuroba-form-only .kuroba-form { width: 100% !important; margin: 0 !important; text-align: left; }
      html.kuroba-form-only .kuroba-form table { width: 100% !important; margin: 0 !important; }
      :where(html.kuroba-form-only .kuroba-form) :where(th, td) { display: block; text-align: left; }
      html.kuroba-form-only .kuroba-form :is(input, textarea, select, button) {
        max-width: 100% !important; box-sizing: border-box !important; font-size: 16px !important;
      }
      html.kuroba-form-only .kuroba-form :is(input[type="submit"], input[type="file"], button) { min-height: 44px; }
      html.kuroba-form-only .kuroba-form textarea[name="body"] { width: 100% !important; height: 96px !important; }
    """.trimIndent()

    fun fillFormScript(fields: Map<String, String>, spoiler: Boolean): String {
      // Gson escapes everything that could end the string or the script
      return """
(function(fields, spoiler, css) {
  if (window.__kurobaFilled) { return; }
  var body = document.querySelector('form[name="post"] textarea[name="body"], textarea[name="body"]');
  var form = body && body.form;
  if (!form) { return; }
  window.__kurobaFilled = true;
  Object.keys(fields).forEach(function(name) {
    var input = form.querySelector('input[name="' + name + '"], textarea[name="' + name + '"]');
    if (!input) { return; }
    input.value = fields[name];
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  var spoilerInput = form.querySelector('input[name="spoiler"][type="checkbox"]');
  if (spoiler && spoilerInput) { spoilerInput.checked = true; }
  function onPosted(response) {
    if (response && response.id) { window.__kurobaPostedNo = String(response.id); }
  }
  document.addEventListener('ajax_after_post', function(event) { onPosted(event.detail); });
  if (window.jQuery) { window.jQuery(document).on('ajax_after_post', function(event, response) { onPosted(response); }); }
  // Captchas may be outside of the form, everything that is added later (like their popups) is not hidden either
  var keep = '[class*="captcha" i], [id*="captcha" i], [class*="challenge" i], [id*="challenge" i], [class*="turnstile" i]';
  for (var node = form; node && node !== document.body; node = node.parentElement) {
    Array.prototype.forEach.call(node.parentElement.children, function(sibling) {
      if (sibling === node || sibling.matches(keep) || sibling.querySelector(keep)) { return; }
      sibling.classList.add('kuroba-hidden');
    });
  }
  form.classList.add('kuroba-form');
  var style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);
  document.documentElement.classList.add('kuroba-form-only');
  window.scrollTo(0, 0);
})(${gson.toJson(fields)}, $spoiler, ${gson.toJson(FORM_ONLY_CSS)});
      """.trim()
    }

    fun sanitizeFileName(name: String): String {
      val safeName = name.replace(Regex("[^\\p{L}\\p{M}\\p{N}._ ()-]"), "_").trim('.', ' ').ifEmpty { "file" }
      val extension = safeName.substringAfterLast('.', "").take(MAX_EXTENSION_LENGTH)

      var baseName = safeName.substringBeforeLast('.')
      while (baseName.toByteArray().size > MAX_FILE_NAME_BYTES) {
        baseName = baseName.dropLast(1)
      }

      return if (extension.isEmpty()) baseName else "$baseName.$extension"
    }
  }
}
