package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.core.site.common.CommonSite
import com.github.k1rakishou.chan.core.site.SiteEndpoints
import com.github.k1rakishou.chan.core.site.http.limitedBodyString
import com.github.k1rakishou.chan.core.site.http.withoutRedirects
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.common.suspendCall
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/**
 * Describes how the site actually looks like, for fixing the support of sites that can't be opened by the developer.
 * Only sends GET requests to the site itself. Has no cookies, field values or ip addresses in it.
 * */
class VichanSiteReport(
  private val site: CommonSite,
  private val boardCode: String
) {
  private val output = StringBuilder()

  suspend fun create(): String = withContext(Dispatchers.IO) {
    val catalogDescriptor = ChanDescriptor.CatalogDescriptor.create(site.descriptor.siteName, boardCode)
    val boardDescriptor = catalogDescriptor.boardDescriptor
    line("Report for ${site.name}, board /$boardCode/")

    // Goes first because it's the one that shows the firewall check
    val boardPageUrl = requireNotNull(site.urlHandler.desktopUrl(catalogDescriptor, null, null)).toHttpUrl()
    section("board page") { describePage(boardPageUrl) }

    var threadNo: Long? = null
    section("catalog") {
      val url = requireNotNull(site.endpoints.catalog(boardDescriptor, SiteEndpoints.ContentType.Json))
      val body = get(url) ?: return@section
      line(body.take(JSON_SNIPPET_LENGTH))

      threadNo = JsonParser.parseString(body).asJsonArray
        .flatMap { page -> page.asJsonObject.getAsJsonArray("threads") }
        .map { thread -> thread.asJsonObject }
        .firstOrNull { thread -> thread.get("sticky")?.asString != "1" }
        ?.get("no")
        ?.asLong
    }

    var threadPage: Document? = null
    val no = threadNo
    if (no != null) {
      val threadDescriptor = ChanDescriptor.ThreadDescriptor.create(site.descriptor.siteName, boardCode, no)

      section("thread page") {
        threadPage = describePage(requireNotNull(site.urlHandler.desktopUrl(threadDescriptor, null, null)).toHttpUrl())
      }

      section("thread json") {
        val url = requireNotNull(site.endpoints.thread(threadDescriptor, SiteEndpoints.ContentType.Json, false))
        val body = get(url) ?: return@section
        line(removeIpAddresses(body).take(JSON_SNIPPET_LENGTH))
        describeFiles(boardDescriptor, JsonParser.parseString(body).asJsonObject.getAsJsonArray("posts"))
      }

      section("other thread urls") {
        listOf("res", "thread").forEach { directory ->
          listOf("json", "html").forEach { extension ->
            get(site.currentDomain.newBuilder().addPathSegments("$boardCode/$directory/$no.$extension").build())
          }
        }
      }
    }

    val page = threadPage
    if (page != null) {
      section("post form scripts") { describeScripts(page) }
    }

    return@withContext removeIpAddresses(output.toString()).take(MAX_REPORT_LENGTH)
  }

  private suspend fun describeFiles(boardDescriptor: BoardDescriptor, posts: JsonArray) {
    val files = posts.map { post -> post.asJsonObject }
      .filter { post -> post.has("tim") && post.has("ext") }
      .distinctBy { post -> post.get("ext") }
      .take(5)
    line("files: ${files.size}")
    files.forEach { file -> describeFile(boardDescriptor, file) }
  }

  private suspend fun describeFile(boardDescriptor: BoardDescriptor, file: JsonObject) {
    val description = listOf("tim", "ext", "fpath", "extra_files").joinToString { name -> "$name=${file.get(name)}" }
    line("file: ${description.take(ERROR_SNIPPET_LENGTH)}")
    val args = SiteEndpoints.makeArgument(
      "tim", file.get("tim").asString,
      "ext", file.get("ext").asString.removePrefix(".")
    )
    get(requireNotNull(site.endpoints.imageUrl(boardDescriptor, args)), readBody = false)
    get(requireNotNull(site.endpoints.thumbnailUrl(boardDescriptor, false, -1, args)), readBody = false)
  }

  private suspend fun describePage(url: HttpUrl): Document? {
    val html = get(url) ?: return null
    val document = Jsoup.parse(html, url.toString())

    line("parsed captcha: " + runCatching { VichanPostForm.parse(html, url).captcha }.getOrElse { it.toString() })
    line(describeHtml(document))

    val captcha = runCatching { VichanPostForm.parse(html, url).captcha }.getOrNull()
    if (captcha is VichanPostForm.Captcha.Text) {
      val fields = get(captcha.url)?.let { body -> runCatching { JsonParser.parseString(body).asJsonObject.keySet() }.getOrNull() }
      line("captcha response fields: $fields")
    }

    return document
  }

  /**
   * The captcha and the attachments are made by the scripts
   * */
  private suspend fun describeScripts(page: Document) {
    val pageUrl = page.baseUri().toHttpUrl()
    val urls = page.select("script[src]")
      .mapNotNull { script -> script.absUrl("src").toHttpUrlOrNull() }
      .filter { url -> url.host == pageUrl.host && url.isHttps == pageUrl.isHttps }
      .distinct()

    urls.filter { url -> POST_FORM_SCRIPT_REGEX.containsMatchIn(url.encodedPath) }
      .take(MAX_SCRIPTS)
      .forEach { url -> get(url)?.let { script -> line(script.take(SCRIPT_LENGTH)) } }

    urls.filter { url -> BUNDLE_REGEX.containsMatchIn(url.encodedPath) }
      .take(MAX_SCRIPTS)
      .forEach { url -> get(url)?.let { script -> line(scriptSnippets(script)) } }
  }

  /**
   * @return null if it's not a successful response
   * */
  private suspend fun get(url: HttpUrl, readBody: Boolean = true): String? {
    val requestBuilder = Request.Builder().url(url)
    site.requestModifier.modifyGenericRequest(site, requestBuilder)

    try {
      return site.proxiedOkHttpClient.okHttpClient()
        .withoutRedirects()
        .suspendCall(requestBuilder.build())
        .use { response ->
          line(
            "GET $url -> ${response.code}, type: ${response.header("Content-Type")}, " +
              "server: ${response.header("Server")}, location: ${response.header("Location")?.substringBefore('?')}"
          )

          if (!readBody) {
            return@use null
          }

          val body = response.limitedBodyString()
          if (!response.isSuccessful) {
            line(Jsoup.parse(body).text().take(ERROR_SNIPPET_LENGTH))
            return@use null
          }

          return@use body
        }
    } catch (error: CancellationException) {
      throw error
    } catch (error: Throwable) {
      line("GET $url -> ${error.errorMessageOrClassName()}")
      return null
    }
  }

  private suspend fun section(name: String, block: suspend () -> Unit) {
    line("\n=== $name ===")

    try {
      block()
    } catch (error: CancellationException) {
      throw error
    } catch (error: Throwable) {
      line("error: ${error.errorMessageOrClassName()}")
    }
  }

  private fun line(text: String) {
    output.append(removeIpAddresses(text)).append('\n')
  }

  companion object {
    private const val JSON_SNIPPET_LENGTH = 2500
    private const val HTML_SNIPPET_LENGTH = 3000
    private const val FORM_LENGTH = 9000
    private const val ERROR_SNIPPET_LENGTH = 300
    private const val MAX_REPORT_LENGTH = 220_000
    private const val SCRIPT_LENGTH = 30_000
    private const val BUNDLE_SNIPPETS_LENGTH = 15_000
    private const val SNIPPET_BEFORE = 300
    private const val SNIPPET_AFTER = 1200
    private const val MAX_SCRIPTS = 10

    private val POST_FORM_SCRIPT_REGEX = Regex("/(load-captcha|postform|post_thread|file-selector)\\.js$")
    private val BUNDLE_REGEX = Regex("/js/dist/[A-Za-z0-9_-]+\\.js$")
    private val SNIPPET_REGEX = Regex("(?i)mccaptcha|captcha_guid|turnstile|upload[-_](voice|poll|oekaki|tegaki|embed)|MediaRecorder")

    private val BOARD_LINK_REGEX = Regex("/([A-Za-z0-9_]+)/(index\\.html|catalog(\\.html)?)?")
    private val IPV4_REGEX = Regex("""\b\d{1,3}(\.\d{1,3}){3}\b""")
    private val IPV6_REGEX = Regex("""\b[0-9a-fA-F]{1,4}(:[0-9a-fA-F]{0,4}){3,7}\b|\b[0-9a-fA-F]{1,4}(:[0-9a-fA-F]{1,4})*::[0-9a-fA-F:]*""")

    internal fun removeIpAddresses(text: String): String {
      return text.replace(IPV4_REGEX, "[ip]").replace(IPV6_REGEX, "[ip]")
    }

    internal fun scriptSnippets(script: String): String {
      val snippets = StringBuilder()
      var end = 0

      for (match in SNIPPET_REGEX.findAll(script)) {
        if (match.range.first < end) {
          continue
        }

        val start = maxOf(end, match.range.first - SNIPPET_BEFORE)
        end = minOf(script.length, match.range.first + SNIPPET_AFTER)
        snippets.append("[$start] ").append(script, start, end).append('\n')
        if (snippets.length >= BUNDLE_SNIPPETS_LENGTH) {
          break
        }
      }

      return snippets.take(BUNDLE_SNIPPETS_LENGTH).toString()
    }

    internal fun describeHtml(document: Document): String {
      return buildString {
        appendLine("title: ${document.title()}")

        val boards = document.select("a[href]")
          .mapNotNull { link ->
            val path = link.absUrl("href").toHttpUrlOrNull()
              ?.takeIf { url -> url.host == document.baseUri().toHttpUrlOrNull()?.host }
              ?.encodedPath
              ?: return@mapNotNull null
            val code = BOARD_LINK_REGEX.matchEntire(path)?.groupValues?.get(1) ?: return@mapNotNull null
            return@mapNotNull "$code (${link.attr("title").ifBlank { link.text() }.take(40)})"
          }
          .distinct()
          .take(100)
        appendLine("boards: $boards")
        appendLine("scripts: ${document.select("script[src]").map { it.attr("src") }.distinct().take(60)}")
        val images = document.select("a[href] img[src]")
          .map { image -> "${image.closest("a")?.attr("href")} (${image.attr("src")})" }
          .distinct()
          .take(40)
        appendLine("images: $images")
        appendLine("forms: ${document.select("form").map { "${it.attr("name")} -> ${it.attr("action")}" }.distinct().take(10)}")

        val firstPost = document.selectFirst(".thread, .post, .opCard")?.clone()
        if (firstPost != null) {
          hideValues(firstPost)
          appendLine("first thread: ${firstPost.outerHtml().take(HTML_SNIPPET_LENGTH)}")
        }

        val form = document.selectFirst("form[name=post]") ?: document.selectFirst("form:has(textarea)")
        if (form == null) {
          appendLine("no post form, page: ${document.body().clone().also(::hideValues).outerHtml().take(HTML_SNIPPET_LENGTH)}")
        } else {
          appendLine("post form: ${form.clone().also(::hideValues).outerHtml().take(FORM_LENGTH)}")
        }

        val outsideCaptcha = document.select("[class*=captcha], [id*=captcha], [class*=turnstile]")
          .filter { element -> form == null || element.parents().none { parent -> parent === form } }
          .take(3)
        outsideCaptcha.forEach { element ->
          appendLine("captcha element: ${element.clone().also(::hideValues).outerHtml().take(HTML_SNIPPET_LENGTH)}")
        }
      }
    }

    private fun hideValues(element: org.jsoup.nodes.Element) {
      // Must be done before cutting the text, a part of an address would not be recognized
      element.textNodes().toList().plus(element.select("*").flatMap { it.textNodes() }).forEach { node ->
        node.text(removeIpAddresses(node.wholeText))
      }
      element.select("input[value]:not([type=submit])").forEach { input ->
        input.attr("value", "(${input.attr("value").length} characters)")
      }
      element.select("textarea").forEach { textarea -> textarea.text("(${textarea.text().length} characters)") }
    }
  }
}
