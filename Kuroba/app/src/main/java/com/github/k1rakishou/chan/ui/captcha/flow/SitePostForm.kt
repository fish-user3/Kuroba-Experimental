package com.github.k1rakishou.chan.ui.captcha.flow

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * What has to be done in the post form of the page that is opened behind the window of the app. The captcha is shown by
 * the app but it's still solved by the user.
 * */
sealed interface SitePostForm {
  /**
   * There is no form (yet), CloudFlare may be checking the browser
   * */
  data object NotLoaded : SitePostForm

  /**
   * There is something that only works on the page itself
   * */
  data object NeedsPage : SitePostForm

  data object NoCaptcha : SitePostForm

  data object CaptchaNotRequested : SitePostForm

  data object CaptchaLoading : SitePostForm

  /**
   * @param imageId is different for every image
   * */
  data class Captcha(val imageId: String, val hint: String) : SitePostForm

  companion object {
    const val MAX_IMAGE_SIDE = 1200
    private const val MAX_HINT_LENGTH = 200
    private const val MAX_ERROR_LENGTH = 300
    private const val MAX_IMAGE_LENGTH = 6 * 1024 * 1024
    private const val IMAGE_PREFIX = "data:image/png;base64,"
    private val INVISIBLE_CHARACTERS_REGEX = Regex("[\\s\\p{C}]+")
    private val gson = Gson()

    /**
     * Doesn't change anything on the page
     * */
    const val STATE_SCRIPT = """
(function() {
  function visible(element) { return !!element && element.getClientRects().length > 0; }
  function anyVisible(selector) { return Array.prototype.some.call(document.querySelectorAll(selector), visible); }
  var form = document.querySelector('.kuroba-form');
  if (!form) { return { state: 'not_loaded' }; }
  var token = form.querySelector('[name="cf-turnstile-response"]');
  if (anyVisible('.turnstile-verification') && !(token && token.value)) { return { state: 'page' }; }
  if (anyVisible('iframe[src*="captcha"], iframe[src*="challenge"]') && !(token && token.value)) { return { state: 'page' }; }
  var box = form.querySelector('.mccaptcha-container');
  if (!box) { return { state: anyVisible('[class*="captcha" i], [id*="captcha" i]') ? 'page' : 'no_captcha' }; }
  if (!visible(box)) { return { state: 'no_captcha' }; }
  var image = box.querySelector('#captcha_image');
  var input = box.querySelector('input[name="captcha_text"]');
  var button = box.querySelector('#show-captcha-button');
  if (!image || !input || !button) { return { state: 'page' }; }
  if (!visible(input)) { return { state: window.__kurobaCaptchaRequested ? 'loading' : 'not_requested' }; }
  if (!image.getAttribute('src') || !image.complete || !image.naturalWidth) { return { state: 'loading' }; }
  if (window.__kurobaImageSrc !== image.src) {
    window.__kurobaImageSrc = image.src;
    window.__kurobaImageNo = (window.__kurobaImageNo || 0) + 1;
  }
  var hint = box.querySelector('.captcha-div p');
  return { state: 'captcha', image: String(window.__kurobaImageNo), hint: hint ? hint.textContent.slice(0, 1000) : '' };
})();
"""

    const val REQUEST_CAPTCHA_SCRIPT = """
(function() {
  var isShown = document.querySelector('.kuroba-form input[name="captcha_text"]').getClientRects().length > 0;
  window.__kurobaCaptchaRequested = true;
  window.__kurobaImageSrc = null;
  document.querySelector(isShown ? '#new-captcha-button' : '#show-captcha-button').click();
  return true;
})();
"""

    // Fails (is null) if the image is from another site
    const val IMAGE_SCRIPT = """
(function() {
  try {
    var image = document.querySelector('.kuroba-form #captcha_image');
    var canvas = document.createElement('canvas');
    canvas.width = Math.min(image.naturalWidth, $MAX_IMAGE_SIDE);
    canvas.height = Math.min(image.naturalHeight, $MAX_IMAGE_SIDE);
    canvas.getContext('2d').drawImage(image, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/png');
  } catch (error) { return null; }
})();
"""

    const val SEND_SCRIPT = """
(function() {
  var send = document.querySelector('.kuroba-form input[type="submit"], .kuroba-form button[type="submit"]');
  if (!send || send.disabled) { return false; }
  send.click();
  return true;
})();
"""

    /**
     * Vichan has its own window instead of the one of the browser. It's closed and the text of it is returned.
     * */
    const val TAKE_ERROR_SCRIPT = """
(function() {
  var message = document.querySelector('#alert_message');
  if (!message || !message.getClientRects().length) { return null; }
  var text = message.textContent.slice(0, 1000);
  var close = document.querySelector('#alert_close, #alert_handler .alert_button');
  if (close) { close.click(); } else { message.remove(); }
  return { error: text };
})();
"""

    fun enterTextScript(text: String): String {
      return """
(function(text) {
  var input = document.querySelector('.kuroba-form input[name="captcha_text"]');
  if (!input) { return false; }
  input.value = text;
  input.dispatchEvent(new Event('input', { bubbles: true }));
  input.dispatchEvent(new Event('change', { bubbles: true }));
  return true;
})(${gson.toJson(text)});
      """.trim()
    }

    /**
     * The site wants to know where the image was tapped.
     * @param x from 0 to 1
     * @param y from 0 to 1
     * */
    fun tapImageScript(x: Float, y: Float): String {
      return """
(function(x, y) {
  var image = document.querySelector('.kuroba-form #captcha_image');
  if (!image) { return false; }
  image.scrollIntoView();
  var rect = image.getBoundingClientRect();
  ['mousedown', 'mouseup', 'click'].forEach(function(type) {
    image.dispatchEvent(new MouseEvent(type, {
      bubbles: true, cancelable: true, view: window, clientX: rect.left + rect.width * x, clientY: rect.top + rect.height * y
    }));
  });
  return true;
})(${x.coerceIn(0f, 1f)}, ${y.coerceIn(0f, 1f)});
      """.trim()
    }

    /**
     * @param json is made by the page, so there can be anything in it
     * */
    fun parseState(json: String?): SitePostForm {
      val state = parseObject(json)
        ?: return NotLoaded

      return when (state.text("state")) {
        "page" -> NeedsPage
        "no_captcha" -> NoCaptcha
        "not_requested" -> CaptchaNotRequested
        "loading" -> CaptchaLoading
        "captcha" -> Captcha(
          imageId = state.text("image").take(16),
          hint = cleanText(state.text("hint"), MAX_HINT_LENGTH)
        )
        else -> NotLoaded
      }
    }

    fun parseError(json: String?): String? {
      return parseObject(json)?.text("error")?.let { error -> cleanError(error) }?.takeIf { it.isNotEmpty() }
    }

    fun cleanError(text: String): String = cleanText(text, MAX_ERROR_LENGTH)

    // Without line breaks and characters that change the direction of the text
    private fun cleanText(text: String, maxLength: Int): String {
      return text.take(maxLength).replace(INVISIBLE_CHARACTERS_REGEX, " ").trim()
    }

    /**
     * @return base64 of a png
     * */
    fun parseImage(json: String?): String? {
      if (json == null || json.length > MAX_IMAGE_LENGTH) {
        return null
      }

      val image = json.trim('"')
      return if (image.startsWith(IMAGE_PREFIX)) image.removePrefix(IMAGE_PREFIX) else null
    }

    private fun parseObject(json: String?): JsonObject? {
      return try {
        json?.let { JsonParser.parseString(it) }?.takeIf { element -> element.isJsonObject }?.asJsonObject
      } catch (ignored: RuntimeException) {
        null
      }
    }

    private fun JsonObject.text(name: String): String {
      return get(name)?.takeIf { element -> element.isJsonPrimitive }?.asString.orEmpty()
    }
  }
}
