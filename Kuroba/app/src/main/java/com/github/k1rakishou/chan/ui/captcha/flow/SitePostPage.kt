package com.github.k1rakishou.chan.ui.captcha.flow

import com.github.k1rakishou.chan.core.manager.ReplyManager
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPoll
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.Gson
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/**
 * @param form how the post form of the page looks like
 * @param fields values for the inputs of the post form
 * @param formActions parts of the form that have to be opened
 * @param cookies are only added when WebView doesn't have a CloudFlare cookie of its own
 * @param onCookies called with all cookies of the page every time it is loaded
 * */
class SitePostPage(
  val url: HttpUrl,
  val form: Form,
  val boardCode: String,
  val threadNo: Long,
  val fields: Map<String, String>,
  val files: List<PostFile>,
  val spoiler: Boolean,
  val formActions: List<String> = emptyList(),
  val checkboxes: Set<String> = emptySet(),
  val poll: VichanPoll? = null,
  val cookies: String?,
  val onCookies: (String) -> Unit
) {
  /**
   * The captcha of the page (only 4chan) is shown by the app and the page stays hidden. Otherwise the site only accepts
   * the post when the user has pressed the button of the page.
   * */
  val captchaInApp: Boolean
    get() = form.url != null

  /**
   * @param text name of the text field
   * @param thread name of the field with the number of the thread
   * @param board name of the field with the board, null if it's only in [url]
   * @param url where the form is sent if that's not on the same host as the page. The answer is shown instead of the
   * page then.
   * */
  class Form(
    val text: String,
    val thread: String,
    val board: String?,
    val url: HttpUrl?
  ) {
    companion object {
      val Vichan = Form(text = "body", thread = "thread", board = "board", url = null)
    }
  }

  sealed interface Answer {
    data class Posted(val result: Result) : Answer
    data class Error(val message: String) : Answer
    data object Unknown : Answer
  }

  /**
   * @param isSupported false if only the page can show it
   * */
  class PageCaptcha(val json: String, val isSupported: Boolean, val names: Set<String> = emptySet())

  /**
   * @param position parts of the width and the height of the visible page, null while the button can't be used
   * */
  class SendButton(val position: Pair<Float, Float>?, val isPopupShown: Boolean, val isCaptchaShown: Boolean)

  class PostFile(val name: String, val file: File)

  /**
   * Both are 0 when not known
   * */
  data class Result(val threadNo: Long, val postNo: Long)

  fun isSitePage(otherUrl: HttpUrl): Boolean = isSameOrigin(otherUrl, url)

  fun isAnswerPage(otherUrl: HttpUrl): Boolean = form.url != null && isSameOrigin(otherUrl, form.url)

  fun isPostRequest(otherUrl: HttpUrl): Boolean {
    if (form.url != null) {
      return isAnswerPage(otherUrl) && otherUrl.encodedPath == form.url.encodedPath
    }

    return isSitePage(otherUrl) && otherUrl.encodedPath.endsWith("/post.php")
  }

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
    return Result(postedThreadNo, url.fragment?.removePrefix("p")?.toLongOrNull() ?: 0L)
  }

  /**
   * @param requestPage is from the headers of the request, not every request has it
   * */
  fun isSentBySite(requestPage: String?): Boolean {
    return requestPage == null || requestPage.toHttpUrlOrNull()?.let { isSitePage(it) } == true
  }

  /**
   * The answer must be about the thread that the post was sent to
   * */
  fun isExpectedAnswer(result: Result): Boolean = threadNo <= 0L || result.threadNo == threadNo

  companion object {
    private fun isSameOrigin(first: HttpUrl, second: HttpUrl): Boolean {
      return first.scheme == second.scheme && first.host == second.host && first.port == second.port
    }

    fun isSameOrigin(first: String, second: HttpUrl): Boolean {
      return first.toHttpUrlOrNull()?.let { url -> isSameOrigin(url, second) } == true
    }

    /**
     * Takes everything that the user has attached to the post
     * */
    suspend fun create(
      url: HttpUrl,
      form: Form,
      chanDescriptor: ChanDescriptor,
      fields: Map<String, String>,
      replyManager: ReplyManager,
      formActions: List<String> = emptyList(),
      checkboxes: Set<String> = emptySet(),
      poll: VichanPoll? = null,
      cookies: String? = null,
      onCookies: (String) -> Unit = {}
    ): SitePostPage {
      val files = replyManager.getSelectedFilesOrdered()
        .map { replyFile -> replyFile to replyFile.getReplyFileMeta().unwrap() }
        // Those belong to another post that is being sent
        .filter { (_, meta) -> meta.fileTakenBy?.let { takenBy -> takenBy.chanDescriptor() == chanDescriptor } ?: true }

      return SitePostPage(
        url = url,
        form = form,
        boardCode = chanDescriptor.boardCode(),
        threadNo = (chanDescriptor as? ChanDescriptor.ThreadDescriptor)?.threadNo ?: 0L,
        fields = fields.filterValues { value -> value.isNotEmpty() },
        files = files.map { (replyFile, meta) -> PostFile(meta.fileName, replyFile.fileOnDisk) },
        spoiler = files.any { (_, meta) -> meta.spoiler },
        formActions = formActions,
        checkboxes = checkboxes,
        poll = poll,
        cookies = cookies,
        onCookies = onCookies
      )
    }

    // "<!-- thread:1,no:2 -->" of 4chan, "no" is 0 for some new threads. Otherwise there is an error.
    const val ANSWER_SCRIPT = """
(function() {
  // Only real comments count, the page may show the same text somewhere else
  var comments = document.createTreeWalker(document, NodeFilter.SHOW_COMMENT);
  while (comments.nextNode()) {
    var posted = /^ thread:(\d{1,19}),no:(\d{1,19}) ${'$'}/.exec(comments.currentNode.data);
    if (posted) { return { thread: posted[1], no: posted[2] }; }
  }
  var error = document.querySelector('#errmsg');
  return { error: error ? error.textContent.slice(0, 1000) : '' };
})();
"""

    /**
     * @param json is made by the page, so there can be anything in it
     * */
    fun parseAnswer(json: String?): Answer {
      val answer = try {
        json?.let { JsonParser.parseString(it) }?.takeIf { element -> element.isJsonObject }?.asJsonObject
      } catch (ignored: RuntimeException) {
        null
      }

      fun text(name: String) = answer?.get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
      val threadNo = text("thread").toLongOrNull() ?: 0L
      val postNo = text("no").toLongOrNull() ?: 0L
      if (postNo > 0L || threadNo > 0L) {
        return Answer.Posted(Result(threadNo.takeIf { it > 0L } ?: postNo, postNo.takeIf { it > 0L } ?: threadNo))
      }

      return text("error").takeIf { it.isNotBlank() }?.let { error -> Answer.Error(error) } ?: Answer.Unknown
    }

    const val POLL_ACTION = "upload-poll"
    private const val MAX_ERROR_LENGTH = 300
    private val INVISIBLE_CHARACTERS_REGEX = Regex("[\\s\\p{C}]+")
    private const val MAX_FILE_NAME_BYTES = 200
    private const val MAX_EXTENSION_LENGTH = 10
    private val POSTED_URL_REGEX = Regex("/(?:res|thread)/(\\d+)[^/]*$")
    private val gson = Gson()

    // The scripts of the page have been executed
    const val IS_FORM_READY = "document.readyState === 'complete' || performance.timing.domContentLoadedEventEnd > 0"

    // The site checks its page when the post is sent, that needs everything that the page loads. But there can be images
    // that take forever.
    const val IS_PAGE_READY = "document.readyState === 'complete' || (performance.timing.domContentLoadedEventEnd > 0 && " +
      "Date.now() - performance.timing.domContentLoadedEventEnd > 10000)"

    // The page has to be loaded again after that
    const val REJECTION_SCRIPT = "String(window.__kurobaRejected || '')"

    // The script of the site that checks the page was not loaded yet, everything else is still fine
    const val REJECTION_NOT_READY = "missing"

    // The site makes something for every post with it, false while it's still loading
    const val IS_INTEGRITY_MODULE_READY_SCRIPT = """
(function() {
  var entries = performance.getEntriesByType('resource').map(function(entry) { return entry.name.split(/[?#]/)[0]; });
  function has(regex) { return entries.some(function(name) { return regex.test(name); }); }
  return !has(/integrity\.js$/) || has(/integrity[^\/]*\.wasm$/);
})();
"""

    const val CLOSE_REJECTION_SCRIPT = """
(function() {
  var button = document.querySelector('#alert_handler .alert_button');
  if (button) { button.click(); }
  window.__kurobaRejected = '';
})();
"""

    // Set by the script below once the site says that the post was accepted (the page is not reloaded in that case)
    const val POSTED_NO_SCRIPT = "(/^\\d{1,19}$/.exec(String(window.__kurobaPostedNo || '')) || [''])[0]"

    // Only the form is shown until this is called
    const val TOGGLE_WHOLE_PAGE_SCRIPT = "document.documentElement.classList.toggle('kuroba-form-only')"

    private val FORM_ONLY_CSS = """
      html.kuroba-form-only .kuroba-hidden { display: none !important; }
      html.kuroba-form-only body { margin: 0 !important; padding: 4px !important; }
      html.kuroba-form-only .kuroba-form { width: 100% !important; margin: 0 !important; text-align: left; }
      html.kuroba-form-only .kuroba-form #postForm { display: table !important; }
      html.kuroba-form-only .kuroba-form table { width: 100% !important; margin: 0 !important; border-spacing: 0 !important; }
      html.kuroba-form-only .kuroba-form th:not(.kuroba-hidden),
      html.kuroba-form-only .kuroba-form td:not(.kuroba-hidden) {
        display: block !important; width: auto !important; padding: 4px 0 !important; text-align: left !important;
      }
      html.kuroba-form-only .kuroba-form input, html.kuroba-form-only .kuroba-form textarea,
      html.kuroba-form-only .kuroba-form select, html.kuroba-form-only .kuroba-form button {
        max-width: 100% !important; box-sizing: border-box !important; font-size: 16px !important;
      }
      html.kuroba-form-only .kuroba-form input[type="submit"], html.kuroba-form-only .kuroba-form input[type="file"],
      html.kuroba-form-only .kuroba-form button { min-height: 44px; }
      html.kuroba-form-only .kuroba-form .passNotice { display: none !important; }
      html.kuroba-check .kuroba-form #t-root { width: 100% !important; height: auto !important; }
      html.kuroba-check .kuroba-form #t-frame { height: 420px !important; }
      html.kuroba-check .kuroba-form tr:not(:has(#t-root)) { display: none !important; }
      html.kuroba-form-only .kuroba-form textarea[name="body"], html.kuroba-form-only .kuroba-form textarea[name="com"] {
        width: 100% !important; height: 96px !important;
      }
      /* The text is above the image, it would be behind the keyboard otherwise. The button is left as it is. */
      html.kuroba-form-only .kuroba-form .captcha-div:not([style*="none"]) {
        display: flex; flex-direction: column; max-width: calc(100vw - 8px); overflow-x: auto;
      }
      html.kuroba-form-only .kuroba-form .captcha-div p { order: -2; }
      html.kuroba-form-only .kuroba-form .captcha-div input { order: -1; width: 100%; min-height: 44px; }
      html.kuroba-form-only .kuroba-form .captcha-div img { align-self: flex-start; flex-shrink: 0; }
    """.trimIndent()

    /**
     * How much space (in dp) the page needs, 0 if the form is not there or the whole page is shown
     * */
    const val CONTENT_HEIGHT_SCRIPT = """
(function() {
  var form = document.querySelector('.kuroba-form');
  if (!form || !document.documentElement.classList.contains('kuroba-form-only')) { return 0; }
  var popup = document.querySelector('#alert_handler');
  var isPopupShown = popup && popup.getClientRects().length > 0;
  return Math.ceil(Math.max(form.getBoundingClientRect().height + 16, isPopupShown ? 320 : 0));
})();
"""

    /**
     * The url of WebView may already be the one of the next page, so the page has to be checked by the script too
     * */
    fun onlyOnSite(url: HttpUrl, script: String): String {
      val port = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
      return "if (location.origin === ${gson.toJson("${url.scheme}://${url.host}$port")}) { $script }"
    }

    /**
     * @param onlyForm false to leave the page as it is, only the text and the files of the user are added then
     * @return a script, its result is "true" when the form was filled
     * */
    fun fillFormScript(
      fields: Map<String, String>,
      spoiler: Boolean,
      hasFiles: Boolean,
      boardCode: String,
      threadNo: Long,
      formActions: List<String> = emptyList(),
      checkboxes: Set<String> = emptySet(),
      form: Form = Form.Vichan,
      onlyForm: Boolean = true
    ): String {
      // Gson escapes everything that could end the string or the script
      return """
(function(fields, spoiler, hasFiles, board, thread, actions, checkboxes, css, names, onlyForm) {
  // The user may have opened a file that somebody has uploaded
  if (window.__kurobaFilled || document.contentType !== 'text/html') { return false; }
  var text = 'textarea[name="' + names.text + '"]';
  var body = document.querySelector('form[name="post"] ' + text + ', ' + text);
  var form = body && body.form;
  if (!form) { return false; }
  // The user may have opened some other thread, the post must not end up there
  var hidden = function(name) {
    var input = form.querySelector('input[name="' + name + '"]');
    return input ? input.value : '';
  };
  if (names.board && hidden(names.board) !== board) { return false; }
  if (names.url && form.action !== names.url) { return false; }
  if (!names.url) {
    // Not "form.action", an input can have the same name
    var target;
    try { target = new URL(form.getAttribute('action') || '', document.baseURI); } catch (error) { return false; }
    if (target.origin !== location.origin || !/\/post\.php${'$'}/.test(target.pathname)) { return false; }
  }
  if (hidden(names.thread) !== thread) { return false; }
  window.__kurobaFilled = true;
  // The form of 4chan is hidden until it's needed
  if (names.url && window.showPostForm) { window.showPostForm(); }
  actions.forEach(function(action) {
    var link = form.querySelector('[data-action="' + action + '"]');
    if (link) { link.click(); }
  });
  checkboxes.forEach(function(name) {
    var checkbox = form.querySelector('input[type="checkbox"][name="' + name + '"]');
    if (checkbox && !checkbox.checked) { checkbox.click(); }
  });
  Object.keys(fields).forEach(function(name) {
    var input = form.querySelector('input[name="' + name + '"], textarea[name="' + name + '"], select[name="' + name + '"]');
    if (!input) { return; }
    var isChoice = function(option) { return option.value === fields[name]; };
    if (input.options && !Array.prototype.some.call(input.options, isChoice)) { return; }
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
  var captcha = '[class*="captcha" i], [id*="captcha" i], input[name*="captcha" i]:not([type="hidden"]), ' +
    '[class*="challenge" i], [id*="challenge" i], [class*="turnstile" i]';
  var send = 'input[type="submit"], button[type="submit"], #postFormError';
  var files = hasFiles ? ', input[type="file"], .dropzone, .file-thumbs' : '';
  if (actions.length) { files += actions.map(function(action) { return ', #' + action.replace('-', '_'); }).join(''); }
  // The rest of the form is only needed when there is something that we don't know about
  var needed = document.querySelector(captcha) && form.querySelector(send) ? captcha + ', ' + send + files : null;
  function hideOthers(parent, selector, except) {
    Array.prototype.forEach.call(parent.children, function(child) {
      if (child === except || child.matches(selector)) { return; }
      if (child.querySelector(selector)) { hideOthers(child, selector); return; }
      child.classList.add('kuroba-hidden');
    });
  }
  // Captchas may be outside of the form
  for (var node = onlyForm ? form : null; node && node !== document.body; node = node.parentElement) {
    hideOthers(node.parentElement, captcha, node);
  }
  if (onlyForm && needed) { hideOthers(form, needed); }
  // Everything that is added to the page later (like popups) is not hidden, but its parents may be
  new MutationObserver(function(mutations) {
    // Some other message may replace it right after that
    var message = document.querySelector('#alert_message');
    var error = message ? message.textContent.slice(0, 1000) : '';
    if (/integrity/i.test(error)) { window.__kurobaRejected = /missing/i.test(error) ? 'missing' : 'failed'; }
    mutations.forEach(function(mutation) {
      Array.prototype.forEach.call(mutation.addedNodes, function(added) {
        if (added.nodeType !== 1 || !(added.matches(captcha) || added.querySelector(captcha))) { return; }
        for (var node = added; node; node = node.parentElement) { node.classList.remove('kuroba-hidden'); }
      });
    });
  }).observe(document.body, { childList: true, subtree: true });
  form.classList.add('kuroba-form');
  if (!onlyForm) { form.scrollIntoView(); return true; }
  var style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);
  document.documentElement.classList.add('kuroba-form-only');
  window.scrollTo(0, 0);
  return true;
})(${gson.toJson(fields)}, $spoiler, $hasFiles, ${gson.toJson(boardCode)}, "${threadNo.takeIf { it > 0L } ?: ""}",
  ${gson.toJson(formActions)}, ${gson.toJson(checkboxes)}, ${gson.toJson(FORM_ONLY_CSS)},
  ${gson.toJson(mapOf("text" to form.text, "thread" to form.thread, "board" to form.board, "url" to form.url?.toString()))}, $onlyForm);
      """.trim()
    }

    /**
     * The page adds the inputs of the poll after its button was clicked
     *
     * @return a script, its result is "true" once everything is filled
     * */
    fun fillPollScript(poll: VichanPoll): String {
      return """
(function(checkboxes, choices, expires) {
  var root = document.querySelector('.kuroba-form #upload_poll');
  function set(input, value) {
    input.value = value;
    ['input', 'change'].forEach(function(name) { input.dispatchEvent(new Event(name, { bubbles: true })); });
  }
  function inputs() { return root.querySelectorAll('input[name="poll-choices[]"]'); }
  if (!root || !inputs().length) { return false; }
  var names = Object.keys(checkboxes).filter(function(name) { return checkboxes[name]; });
  var found = names.map(function(name) { return root.querySelector('input[type="checkbox"][name="' + name + '"]'); });
  var time = root.querySelector('input[name="poll-expires"]');
  if (found.indexOf(null) >= 0 || (expires && !time)) { return false; }
  while (inputs().length < choices.length) {
    var count = inputs().length;
    var links = root.querySelectorAll('a');
    if (!links.length) { return false; }
    links[links.length - 1].click();
    if (inputs().length <= count) { return false; }
  }
  found.forEach(function(checkbox) { if (!checkbox.checked) { checkbox.click(); } });
  if (expires) { set(time, expires); }
  choices.forEach(function(choice, index) { set(inputs()[index], choice); });
  return true;
})(${gson.toJson(poll.checkboxes)}, ${gson.toJson(poll.choices)}, ${gson.toJson(poll.expires)});
      """.trim()
    }

    const val SEND_BUTTON_CLICKED = "clicked"
    const val SEND_BUTTON_DISABLED = "disabled"

    const val SEND_SCRIPT = """
(function() {
  var send = document.querySelector('.kuroba-form input[type="submit"], .kuroba-form button[type="submit"]');
  if (!send) { return 'missing'; }
  if (send.disabled) { return '$SEND_BUTTON_DISABLED'; }
  send.click();
  return '$SEND_BUTTON_CLICKED';
})();
"""

    /**
     * Where the send button is. Only finds it, the tap of the user on the button of the app is passed on by WebView.
     * */
    const val FIND_SEND_BUTTON_SCRIPT = """
(function() {
  function isShown(element) { return element.getClientRects().length > 0; }
  var send = document.querySelector('.kuroba-form input[type="submit"], .kuroba-form button[type="submit"]');
  if (!send || !isShown(send)) { return { state: 'missing' }; }
  var popup = document.querySelector('#alert_handler');
  if (popup && isShown(popup)) { return { state: 'popup' }; }
  var captchas = document.querySelectorAll('.kuroba-form input[name*="captcha" i]:not([type="hidden"]), ' +
    '.kuroba-form [id*="captcha" i], .kuroba-form [class*="turnstile" i]');
  var isCaptchaShown = Array.prototype.some.call(captchas, isShown);
  if (send.disabled) { return { state: 'disabled', captcha: isCaptchaShown }; }
  send.scrollIntoView({ block: 'nearest' });
  var rect = send.getBoundingClientRect();
  var x = rect.left + rect.width / 2, y = rect.top + rect.height / 2;
  if (document.elementFromPoint(x, y) !== send) { return { state: 'covered', captcha: isCaptchaShown }; }
  var view = window.visualViewport;
  return {
    state: 'ready',
    captcha: isCaptchaShown,
    x: (x - view.offsetLeft) / view.width,
    y: (y - view.offsetTop) / view.height
  };
})();
"""

    /**
     * @param json is made by the page, so there can be anything in it
     * */
    fun parseSendButton(json: String?): SendButton {
      val button = try {
        json?.let { JsonParser.parseString(it) }?.takeIf { element -> element.isJsonObject }?.asJsonObject
      } catch (ignored: RuntimeException) {
        null
      }

      fun value(name: String) = button?.get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
      val x = value("x").toFloatOrNull()?.takeIf { it > 0f && it < 1f }
      val y = value("y").toFloatOrNull()?.takeIf { it > 0f && it < 1f }

      return SendButton(
        position = if (value("state") == "ready" && x != null && y != null) x to y else null,
        isPopupShown = value("state") == "popup",
        isCaptchaShown = value("captcha") == "true"
      )
    }

    const val CAPTCHA_REQUESTED = "requested"

    // The page of 4chan loads its captcha in a frame that sends it to the page, the page is not changed by reading it.
    // The button is disabled while 4chan doesn't want to be asked for another one.
    const val REQUEST_CAPTCHA_SCRIPT = """
(function() {
  var button = document.querySelector('.kuroba-form #t-load');
  if (!button) { return 'missing'; }
  if (!window.__kurobaWatchingCaptcha) {
    window.__kurobaWatchingCaptcha = true;
    window.addEventListener('message', function(event) {
      if (event.origin !== 'https://sys.4chan.org' || !event.data || !event.data.twister) { return; }
      window.__kurobaCaptcha = JSON.stringify(event.data.twister);
    });
  }
  if (button.disabled) { return 'waiting'; }
  window.__kurobaCaptcha = '';
  button.click();
  return 'requested';
})();
"""

    /**
     * 4chan shows the check of CloudFlare in a frame that is only 80px high, the button would be outside of it
     * */
    fun showCheckScript(isShown: Boolean): String {
      return "document.documentElement.classList.toggle('kuroba-check', $isShown); " +
        "if ($isShown) { window.scrollTo(0, 0); }"
    }

    // Nothing that the user has written, only what the page shows around the captcha
    const val REPORT_SCRIPT = """
(function() {
  function text(selector) {
    var element = document.querySelector(selector);
    return element ? String(element.innerText || '').trim().slice(0, 300) : null;
  }
  var button = document.querySelector('#t-load');
  return {
    title: /moment|cloudflare|attention/i.test(document.title) ? document.title.slice(0, 80) : 'other',
    ready: document.readyState,
    form: !!document.querySelector('.kuroba-form'),
    captcha: text('#t-root'),
    message: text('#t-msg'),
    error: text('#postFormError'),
    popup: text('#alert_message'),
    poll: Array.prototype.map.call(document.querySelectorAll(
      '#upload_poll input, #upload_poll select, #upload_poll textarea, #upload_poll button, #upload_poll a'
    ), function(field) {
      var parts = [field.tagName, field.type, field.name, field.id, field.placeholder, field.dataset.action];
      return parts.join('|').slice(0, 100);
    }).slice(0, 20),
    resources: performance.getEntriesByType('resource').filter(function(entry) {
      return !/^(img|image|css|video)$/.test(entry.initiatorType);
    }).slice(-30).map(function(entry) {
      var name = entry.name.split(/[?#]/)[0].replace(/\d{4,}/g, 'N').slice(-60);
      return Math.round(entry.startTime) + '-' + Math.round(entry.responseEnd) + ' ' + name;
    }),
    button: button ? (button.disabled ? 'disabled ' : 'enabled ') + String(button.textContent).slice(0, 40) : null,
    frames: Array.prototype.map.call(document.querySelectorAll('iframe'), function(frame) {
      return String(frame.src).split('?')[0].slice(0, 80) + ' ' + frame.offsetWidth + 'x' + frame.offsetHeight;
    }).slice(0, 10)
  };
})();
"""

    const val CAPTCHA_SCRIPT = "String(window.__kurobaCaptcha || '')"

    /**
     * @param result of [CAPTCHA_SCRIPT]
     * @return null if there is nothing yet
     * */
    fun parseCaptcha(result: String?): PageCaptcha? {
      val json = try {
        result?.let { JsonParser.parseString(it) }?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotEmpty() }
      } catch (ignored: RuntimeException) {
        null
      }
      if (json == null) {
        return null
      }

      val captcha = try {
        JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
      } catch (ignored: RuntimeException) {
        null
      }
      // hCaptcha and tasks that only the page can show
      val isSupported = captcha != null && !captcha.has("mpcd") && !captcha.has("extTask")
      return PageCaptcha(json, isSupported, captcha?.keySet().orEmpty())
    }

    /**
     * @param captcha names and values of the inputs with the solution
     * */
    fun captchaScript(captcha: Map<String, String>): String {
      return """
(function(fields) {
  var form = document.querySelector('.kuroba-form');
  if (!form) { return false; }
  Object.keys(fields).forEach(function(name) {
    var input = form.querySelector('[name="' + name + '"]');
    if (!input) {
      input = document.createElement('input');
      input.type = 'hidden';
      input.name = name;
      form.appendChild(input);
    }
    input.value = fields[name];
  });
  return true;
})(${gson.toJson(captcha)});
      """.trim()
    }

    /**
     * The files are sent to the page in parts, base64 has no characters that need to be escaped
     * */
    fun filePartScript(fileIndex: Int, base64Part: String): String {
      return "((window.__kurobaFiles = window.__kurobaFiles || [])[$fileIndex] = " +
        "window.__kurobaFiles[$fileIndex] || []).push('$base64Part'); true"
    }

    /**
     * The result is "true" when the files were attached to the form
     * */
    fun attachFilesScript(names: List<String>, mimeTypes: List<String>): String {
      return """
(function(names, types) {
  var parts = window.__kurobaFiles || [];
  delete window.__kurobaFiles;
  var input = document.querySelector('.kuroba-form input[type="file"]');
  var dropzone = document.querySelector('.kuroba-form .dropzone');
  if (!input && !dropzone) { return false; }
  var transfer = new DataTransfer();
  names.forEach(function(name, index) {
    var bytes = (parts[index] || []).map(function(part) {
      return Uint8Array.from(atob(part), function(char) { return char.charCodeAt(0); });
    });
    transfer.items.add(new File(bytes, name, { type: types[index] }));
  });
  if (dropzone) {
    dropzone.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: transfer }));
    return true;
  }
  if (names.length > 1 && !input.multiple) { return false; }
  input.files = transfer.files;
  input.dispatchEvent(new Event('change', { bubbles: true }));
  return input.files.length === names.length;
})(${gson.toJson(names)}, ${gson.toJson(mimeTypes)});
      """.trim()
    }

    /**
     * The result is "true" when the page has really taken the files that were dropped on it
     * */
    fun filesAttachedScript(count: Int): String {
      return "(function() { var thumbs = document.querySelector('.kuroba-form .file-thumbs'); " +
        "return !thumbs || thumbs.childElementCount >= $count; })()"
    }

    /**
     * Without line breaks and characters that change the direction of the text
     * */
    fun cleanError(text: String): String {
      return text.take(MAX_ERROR_LENGTH).replace(INVISIBLE_CHARACTERS_REGEX, " ").trim()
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
