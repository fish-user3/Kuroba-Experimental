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

  /**
   * What is known about the request with the post
   * */
  enum class PostRequest {
    NotSent,
    Pending,

    /** The site has answered that there is no new post */
    Rejected,

    /** It has ended but there is no usable answer, the post may have been created */
    Unknown
  }

  /**
   * @param message of the window that the page has shown (or null)
   * @param error is from the answer to the request (or null)
   * */
  data class SendState(val request: PostRequest, val message: String?, val error: String?)

  sealed interface SendResult {
    data object Waiting : SendResult

    /** There is no new post, so it's safe to send it again */
    data class Failed(val message: String?) : SendResult

    /** The post must not be sent again without the user knowing */
    data class Unknown(val message: String?) : SendResult
  }

  enum class ClickResult { Sent, NotSent, Blocked }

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
  // CloudFlare adds tiny or invisible frames that nobody has to do anything with
  function anyFrameVisible(selector) {
    return Array.prototype.some.call(document.querySelectorAll(selector), function(frame) {
      var rect = frame.getBoundingClientRect();
      return rect.width > 30 && rect.height > 30 && getComputedStyle(frame).visibility !== 'hidden';
    });
  }
  function anyVisible(selector) { return Array.prototype.some.call(document.querySelectorAll(selector), visible); }
  var form = document.querySelector('.kuroba-form');
  if (!form) { return { state: 'not_loaded' }; }
  var token = form.querySelector('[name="cf-turnstile-response"]');
  if (anyVisible('.turnstile-verification') && !(token && token.value)) { return { state: 'page' }; }
  if (anyFrameVisible('iframe[src*="captcha"], iframe[src*="challenge"]') && !(token && token.value)) { return { state: 'page' }; }
  var box = form.querySelector('.mccaptcha-container');
  if (!box) { return { state: anyVisible('[class*="captcha" i], [id*="captcha" i]') ? 'page' : 'no_captcha' }; }
  if (!visible(box)) { return { state: 'no_captcha' }; }
  var image = box.querySelector('#captcha_image');
  var input = box.querySelector('input[name="captcha_text"]');
  var button = box.querySelector('#show-captcha-button');
  if (!image || !input || !button) { return { state: 'page' }; }
  if (!visible(input)) { return { state: window.__kurobaCaptchaRequested ? 'loading' : 'not_requested' }; }
  if (!image.getAttribute('src') || !image.complete || !image.naturalWidth) { return { state: 'loading' }; }
  // There is some other image without an id while the next captcha is loading
  var guid = box.querySelector('input[name="guid"]');
  if (guid && !guid.value) { return { state: 'loading' }; }
  // The image is also changed after tapping it, but it's still the same captcha
  var captchaId = guid ? guid.value : image.src;
  if (window.__kurobaCaptchaId !== captchaId) {
    window.__kurobaCaptchaId = captchaId;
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
  window.__kurobaCaptchaId = null;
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

    // The site disables the button until it knows whether the browser has to be checked
    const val SEND_BUTTON_DISABLED = "disabled"

    /**
     * The result is "true", "false" or [SEND_BUTTON_DISABLED]
     * */
    const val SEND_SCRIPT = """
(function() {
  var send = document.querySelector('.kuroba-form input[type="submit"], .kuroba-form button[type="submit"]');
  if (!send) { return false; }
  if (send.disabled) { return '$SEND_BUTTON_DISABLED'; }
  window.__kurobaPost = { request: 'not_sent' };
  if (!window.__kurobaWatchingPosts) {
    window.__kurobaWatchingPosts = true;
    var isPost = function(method, url) {
      try {
        return String(method).toUpperCase() === 'POST' && /\/post\.php${'$'}/.test(new URL(url, location.href).pathname);
      } catch (error) { return false; }
    };
    var onAnswer = function(post, text, status, cloudflare) {
      var answer = null;
      try { answer = JSON.parse(text); } catch (error) { }
      var redirect = answer && !answer.error && /#q?(\d+)${'$'}/.exec(String(answer.redirect || ''));
      if (answer && (answer.id || redirect)) {
        window.__kurobaPostedNo = String(answer.id || redirect[1]);
      } else if (cloudflare === 'challenge' || status === 405) {
        // The browser or the captcha has to be checked first
        post.request = 'rejected';
      } else if (answer && (answer.error || answer.banned)) {
        post.error = typeof answer.error === 'string' ? answer.error.slice(0, 1000) : '';
        post.request = 'rejected';
      } else {
        post.request = 'unknown';
      }
    };
    var xhr = XMLHttpRequest.prototype, open = xhr.open, sendRequest = xhr.send, realFetch = window.fetch;
    xhr.open = function(method, url) {
      this.__kurobaIsPost = isPost(method, url);
      return open.apply(this, arguments);
    };
    xhr.send = function() {
      if (this.__kurobaIsPost) {
        var post = window.__kurobaPost;
        post.request = 'pending';
        this.addEventListener('loadend', function() {
          var isText = this.responseType === '' || this.responseType === 'text';
          var text = isText ? this.responseText : JSON.stringify(this.response);
          onAnswer(post, text, this.status, this.getResponseHeader('cf-mitigated'));
        });
      }
      return sendRequest.apply(this, arguments);
    };
    window.fetch = function(input, init) {
      var result = realFetch.apply(window, arguments);
      if (isPost((init && init.method) || (input && input.method), (input && input.url) || input)) {
        var post = window.__kurobaPost;
        post.request = 'pending';
        result.then(function(response) {
          return response.clone().text().then(function(text) {
            onAnswer(post, text, response.status, response.headers.get('cf-mitigated'));
          });
        }).catch(function() { post.request = 'unknown'; });
      }
      return result;
    };
  }
  send.click();
  return true;
})();
"""

    /**
     * Doesn't change anything on the page. The result is "sent", "blocked" (there is a message of the site) or "not_sent".
     * */
    const val CLICK_RESULT_SCRIPT = """
(function() {
  var request = (window.__kurobaPost || {}).request;
  // Another page was opened
  if (!request || request !== 'not_sent') { return 'sent'; }
  var message = document.querySelector('#alert_message');
  return message && message.getClientRects().length ? 'blocked' : 'not_sent';
})();
"""

    /**
     * Vichan has its own window instead of the one of the browser. It's closed and the text of it is returned.
     * */
    const val TAKE_SEND_STATE_SCRIPT = """
(function() {
  var post = window.__kurobaPost || {};
  var state = { request: post.request || '', error: post.error || '', message: '' };
  var message = document.querySelector('#alert_message');
  if (!message || !message.getClientRects().length) { return state; }
  state.message = message.textContent.slice(0, 1000);
  var close = document.querySelector('#alert_close, #alert_handler .alert_button');
  if (close) { close.click(); } else { message.remove(); }
  return state;
})();
"""

    // The page may show its message a bit before or after the request
    private const val MESSAGE_WAIT_TIME_MS = 2_000L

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

    fun parseSendState(json: String?): SendState {
      val state = parseObject(json)
        ?: return SendState(PostRequest.NotSent, message = null, error = null)

      return SendState(
        request = when (state.text("request")) {
          "pending" -> PostRequest.Pending
          "rejected" -> PostRequest.Rejected
          "unknown" -> PostRequest.Unknown
          else -> PostRequest.NotSent
        },
        message = cleanError(state.text("message")).takeIf { it.isNotEmpty() },
        error = cleanError(state.text("error")).takeIf { it.isNotEmpty() }
      )
    }

    /**
     * Pages also show messages that have nothing to do with the post, so a message alone doesn't mean that the post
     * wasn't created.
     * @param message the last one since the post was sent
     * @param stateTime since the last change of [request] or [message]
     * */
    fun sendResult(request: PostRequest, message: String?, error: String?, stateTime: Long): SendResult {
      return when (request) {
        PostRequest.Pending -> SendResult.Waiting
        PostRequest.Rejected -> when {
          error != null -> SendResult.Failed(error)
          message != null || stateTime >= MESSAGE_WAIT_TIME_MS -> SendResult.Failed(message)
          else -> SendResult.Waiting
        }
        PostRequest.Unknown -> if (stateTime >= MESSAGE_WAIT_TIME_MS) SendResult.Unknown(message) else SendResult.Waiting
        // Something on the page didn't let the post be sent
        PostRequest.NotSent -> {
          if (message != null && stateTime >= MESSAGE_WAIT_TIME_MS) SendResult.Failed(message) else SendResult.Waiting
        }
      }
    }

    /**
     * It must not be clicked again unless it's certain that nothing was sent
     * */
    fun parseClickResult(json: String?): ClickResult {
      return when (json?.trim('"')) {
        "not_sent" -> ClickResult.NotSent
        "blocked" -> ClickResult.Blocked
        else -> ClickResult.Sent
      }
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
