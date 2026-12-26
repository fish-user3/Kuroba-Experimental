package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import android.text.SpannableStringBuilder
import androidx.core.text.htmlEncode
import com.github.k1rakishou.chan.core.site.sites.archive.NativeArchivePost
import com.github.k1rakishou.chan.core.site.sites.archive.NativeArchivePostList
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.array
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.github.k1rakishou.chan.core.site.sites.search.GigglegridSearchParams
import com.github.k1rakishou.chan.core.site.sites.search.PageCursor
import com.github.k1rakishou.chan.core.site.sites.search.SearchEntry
import com.github.k1rakishou.chan.core.site.sites.search.SearchEntryPost
import com.github.k1rakishou.chan.core.site.sites.search.SearchResult
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import com.google.gson.JsonObject
import okhttp3.HttpUrl
import org.joda.time.DateTime

/**
 * Lists of posts that only the API of the site has. The texts of the posts are trees there, not html.
 * */
internal object GigglegridSearch {
  private const val MAX_POSTS = 200
  private const val MAX_FILES = 16
  private const val MAX_DEPTH = 16
  private const val MAX_COMMENT_LENGTH = 16_000
  private const val MAX_EXCERPT_LENGTH = 300
  private val BOARD_CODE_REGEX = Regex("[A-Za-z0-9_-]{1,32}")

  fun parseArchive(json: JsonObject, page: Int): NativeArchivePostList {
    val posts = json.array("threads").take(MAX_POSTS).mapNotNull { thread ->
      val threadNo = thread.long("thread_no").takeIf { it > 0 }
        ?: return@mapNotNull null

      val texts = listOf(thread.string("subject"), thread.string("raw_excerpt"))
        .map { text -> text.orEmpty().singleLine(MAX_EXCERPT_LENGTH) }
        .filter { text -> text.isNotEmpty() }
      return@mapNotNull NativeArchivePost.GigglegridNativeArchivePost(threadNo, texts.joinToString(separator = " \u2014 "))
    }.distinctBy { post -> post.threadNo }

    return NativeArchivePostList(
      nextPage = nextPage(json, page),
      posts = posts
    )
  }

  fun parseSearchResult(json: JsonObject, searchParams: GigglegridSearchParams, siteUrl: HttpUrl): SearchResult.Success {
    val posts = json.array("results").take(MAX_POSTS).mapNotNull { post -> parsePost(post, searchParams, siteUrl) }

    return SearchResult.Success(
      searchParams = searchParams,
      searchEntries = if (posts.isEmpty()) emptyList() else listOf(SearchEntry(posts)),
      nextPageCursor = nextPage(json, searchParams.getCurrentPage())?.let { page -> PageCursor.Page(page) } ?: PageCursor.End,
      totalFoundEntries = json.long("total").coerceIn(0L, Int.MAX_VALUE - 1L).toInt()
    )
  }

  private fun nextPage(json: JsonObject, page: Int): Int? = (page + 1).takeIf { nextPage -> nextPage <= json.long("total_pages") }

  private fun parsePost(post: JsonObject, searchParams: GigglegridSearchParams, siteUrl: HttpUrl): SearchEntryPost? {
    val boardCode = post.string("board_slug")?.takeIf { code -> BOARD_CODE_REGEX.matches(code) } ?: return null
    // Those that wait for the approval don't have a number
    val postNo = post.long("post_no").takeIf { it > 0 } ?: return null
    val threadNo = post.long("thread_no").takeIf { it > 0 } ?: return null

    return SearchEntryPost(
      isOp = post.boolean("is_op"),
      name = SpannableStringBuilder(post.string("name").orEmpty().singleLine(100)),
      subject = SpannableStringBuilder(post.string("subject").orEmpty().singleLine(200)),
      postDescriptor = PostDescriptor.create(
        boardDescriptor = BoardDescriptor.create(searchParams.siteDescriptor, boardCode),
        threadNo = threadNo,
        postNo = postNo,
        postSubNo = 0L
      ),
      dateTime = DateTime(post.string("created_at")?.let { time -> parseTime(time) } ?: 0L),
      postImageUrlRawList = post.array("attachments")
        .take(MAX_FILES)
        .filter { file -> !file.boolean("is_spoiler") }
        .mapNotNull { file -> thumbnailUrl(file.string("thumb_url"), siteUrl) },
      commentRaw = SpannableStringBuilder(commentToHtml(post.array("body_ast")))
    )
  }

  private fun thumbnailUrl(path: String?, siteUrl: HttpUrl): HttpUrl? {
    return path?.let { siteUrl.resolve(it) }
      ?.takeIf { url -> url.host == siteUrl.host && url.scheme == siteUrl.scheme }
  }

  internal fun commentToHtml(nodes: List<JsonObject>): String {
    val html = StringBuilder()
    nodes.forEach { node -> appendNode(html, node, depth = 0) }
    return html.toString()
  }

  private fun appendNode(html: StringBuilder, node: JsonObject, depth: Int) {
    if (depth > MAX_DEPTH || html.length > MAX_COMMENT_LENGTH) {
      return
    }

    fun append(text: String?) {
      html.append(text.orEmpty().take(MAX_COMMENT_LENGTH).htmlEncode().replace("\n", "<br>"))
    }

    when (val type = node.string("type")) {
      "text",
      "code" -> append(node.string("value"))
      "linebreak" -> html.append("<br>")
      "quote" -> append((if (node.boolean("cross_board")) ">>>/${node.string("board")}/" else ">>") + node.long("post_no"))
      "board_link" -> append(">>>/${node.string("board")}/")
      "link" -> append(node.string("href"))
      "emote" -> append("[${node.string("slug")}]")
      "dice" -> append("${node.string("expr")} = ${node.long("total")}")
      "fortune" -> append(node.string("label"))
      "player_command" -> append("#${node.string("command")} ${node.string("url").orEmpty()}".trim())
      else -> {
        val tag = when (type) {
          "spoiler" -> "s"
          "bold" -> "b"
          "italic" -> "i"
          "greentext" -> "span"
          else -> null
        }

        tag?.let { html.append("<$it>") }
        node.array("children").forEach { child -> appendNode(html, child, depth + 1) }
        tag?.let { html.append("</$it>") }
      }
    }
  }
}
