package com.github.k1rakishou.chan.ui.captcha.flow

import com.google.gson.Gson
import okhttp3.HttpUrl
import java.io.File

/**
 * @param fields values for the inputs of the post form
 * @param formActions parts of the form that have to be opened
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
  val formActions: List<String> = emptyList(),
  val checkboxes: Set<String> = emptySet(),
  val cookies: String?,
  val onCookies: (String) -> Unit
) {
  /**
   * The poll can only be filled in on the page
   * */
  val onlyOnPage: Boolean
    get() = POLL_ACTION in formActions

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
    const val POLL_ACTION = "upload-poll"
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
      html.kuroba-form-only body { margin: 0 !important; padding: 4px !important; }
      html.kuroba-form-only .kuroba-form { width: 100% !important; margin: 0 !important; text-align: left; }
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
      html.kuroba-form-only .kuroba-form textarea[name="body"] { width: 100% !important; height: 96px !important; }
    """.trimIndent()

    /**
     * The url of WebView may already be the one of the next page, so the page has to be checked by the script too
     * */
    fun onlyOnSite(url: HttpUrl, script: String): String {
      val port = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
      return "if (location.origin === ${gson.toJson("${url.scheme}://${url.host}$port")}) { $script }"
    }

    /**
     * The result is "true" when the form was filled
     * */
    fun fillFormScript(
      fields: Map<String, String>,
      spoiler: Boolean,
      hasFiles: Boolean,
      boardCode: String,
      threadNo: Long,
      formActions: List<String> = emptyList(),
      checkboxes: Set<String> = emptySet()
    ): String {
      // Gson escapes everything that could end the string or the script
      return """
(function(fields, spoiler, hasFiles, board, thread, actions, checkboxes, css) {
  if (window.__kurobaFilled) { return false; }
  var body = document.querySelector('form[name="post"] textarea[name="body"], textarea[name="body"]');
  var form = body && body.form;
  if (!form) { return false; }
  // The user may have opened some other thread, the post must not end up there
  var hidden = function(name) {
    var input = form.querySelector('input[name="' + name + '"]');
    return input ? input.value : '';
  };
  if (hidden('board') !== board || hidden('thread') !== thread) { return false; }
  window.__kurobaFilled = true;
  actions.forEach(function(action) {
    var link = form.querySelector('[data-action="' + action + '"]');
    if (link) { link.click(); }
  });
  checkboxes.forEach(function(name) {
    var checkbox = form.querySelector('input[type="checkbox"][name="' + name + '"]');
    if (checkbox && !checkbox.checked) { checkbox.click(); }
  });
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
  var captcha = '[class*="captcha" i], [id*="captcha" i], input[name*="captcha" i]:not([type="hidden"]), ' +
    '[class*="challenge" i], [id*="challenge" i], [class*="turnstile" i]';
  var send = 'input[type="submit"], button[type="submit"]';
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
  for (var node = form; node && node !== document.body; node = node.parentElement) {
    hideOthers(node.parentElement, captcha, node);
  }
  if (needed) { hideOthers(form, needed); }
  // Everything that is added to the page later (like popups) is not hidden, but its parents may be
  new MutationObserver(function(mutations) {
    mutations.forEach(function(mutation) {
      Array.prototype.forEach.call(mutation.addedNodes, function(added) {
        if (added.nodeType !== 1 || !(added.matches(captcha) || added.querySelector(captcha))) { return; }
        for (var node = added; node; node = node.parentElement) { node.classList.remove('kuroba-hidden'); }
      });
    });
  }).observe(document.body, { childList: true, subtree: true });
  form.classList.add('kuroba-form');
  var style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);
  document.documentElement.classList.add('kuroba-form-only');
  window.scrollTo(0, 0);
  return true;
})(${gson.toJson(fields)}, $spoiler, $hasFiles, ${gson.toJson(boardCode)}, "${threadNo.takeIf { it > 0L } ?: ""}",
  ${gson.toJson(formActions)}, ${gson.toJson(checkboxes)}, ${gson.toJson(FORM_ONLY_CSS)});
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
