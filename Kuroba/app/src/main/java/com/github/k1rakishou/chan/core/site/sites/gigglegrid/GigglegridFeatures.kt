package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Everything the site has besides plain text and files: emotes, gifs, flags, polls, voice chats, the shared player...
 * */
class GigglegridFeatures(
  private val siteUrl: () -> HttpUrl,
  private val client: () -> GigglegridPostingClient,
  private val currentTime: () -> Long = { System.currentTimeMillis() }
) {
  private val cache = ConcurrentHashMap<String, CachedValue>()
  private val cacheMutex = Mutex()

  private val extras = ConcurrentHashMap<ChanDescriptor, CachedExtras>()
  private val extrasMutexes = ConcurrentHashMap<ChanDescriptor, Mutex>()

  private val postDrafts = ConcurrentHashMap<ChanDescriptor, MutableStateFlow<GigglegridPostDraft>>()

  fun postDraft(chanDescriptor: ChanDescriptor): MutableStateFlow<GigglegridPostDraft> {
    return postDrafts.getOrPut(chanDescriptor) { MutableStateFlow(GigglegridPostDraft()) }
  }

  fun onPosted(chanDescriptor: ChanDescriptor) {
    postDrafts[chanDescriptor]?.let { draft -> draft.value = GigglegridPostDraft() }
  }

  suspend fun boardFeatures(boardCode: String): GigglegridBoardFeatures? {
    val boards = cached("boards") {
      val gifPickerEnabled = client().api("GET", listOf("site-config")).boolean("gif_picker_enabled")
      return@cached GigglegridBoardFeatures.parseBoards(client().api("GET", listOf("boards")), gifPickerEnabled)
    }

    return boards.firstOrNull { board -> board.boardCode == boardCode }
  }

  /**
   * @return null if the site wasn't asked about it yet
   * */
  @Suppress("UNCHECKED_CAST")
  fun boardFeaturesOrNull(boardCode: String): GigglegridBoardFeatures? {
    val boards = cache[cacheKey("boards")]?.value as? List<GigglegridBoardFeatures>
    return boards?.firstOrNull { board -> board.boardCode == boardCode }
  }

  suspend fun emotes(boardCode: String): List<GigglegridCatalogItem> {
    return cached("emotes/$boardCode") {
      GigglegridCatalogItem.parseEmotes(client().api("GET", listOf("emotes"), mapOf("board" to boardCode)), siteUrl())
    }
  }

  suspend fun flags(features: GigglegridBoardFeatures): List<GigglegridCatalogItem> {
    return cached("flags/${features.boardCode}") {
      val query = mapOf("board" to features.boardCode)

      val flags = if (features.flags) {
        GigglegridCatalogItem.parseFlags(client().api("GET", listOf("vrils"), query), siteUrl()) +
          GigglegridCatalogItem.letterFlags(siteUrl())
      } else {
        emptyList()
      }

      val geoFlags = if (features.geoFlagPick) {
        GigglegridCatalogItem.parseGeoFlags(client().api("GET", listOf("geo-catalog"), query), siteUrl())
      } else {
        emptyList()
      }

      return@cached (flags + geoFlags).distinctBy { flag -> flag.slug }
    }
  }

  suspend fun gifs(query: String, page: Int): GigglegridGif.Page {
    val params = linkedMapOf<String, String>()
    if (query.isNotBlank()) {
      params["q"] = query.trim().take(MAX_QUERY_LENGTH)
    }
    params["page"] = page.toString()
    params["per_page"] = GIFS_PER_PAGE.toString()

    val endpoint = if (query.isNotBlank()) "search" else "trending"
    return GigglegridGif.parsePage(client().api("GET", listOf("gifs", endpoint), params))
  }

  suspend fun gifCategories(): List<GigglegridGif.Category> {
    return cached("gif_categories") {
      GigglegridGif.parseCategories(client().api("GET", listOf("gifs", "categories")))
    }
  }

  suspend fun poll(postDescriptor: PostDescriptor): GigglegridPoll {
    return parsePoll(postDescriptor, client().api("GET", postPath(postDescriptor) + "poll"))
  }

  suspend fun vote(postDescriptor: PostDescriptor, choices: Collection<Int>): GigglegridPoll {
    val body = JsonObject()
    body.add("choices", JsonArray().also { array -> choices.sorted().forEach { choice -> array.add(choice) } })

    return parsePoll(
      postDescriptor,
      client().api("POST", postPath(postDescriptor) + listOf("poll", "vote"), body = body, scope = "poll_vote")
    )
  }

  /**
   * Lets the creator of the poll see the hidden results.
   * */
  suspend fun revealPoll(postDescriptor: PostDescriptor): GigglegridPoll {
    return parsePoll(postDescriptor, client().api("POST", postPath(postDescriptor) + listOf("poll", "reveal")))
  }

  suspend fun player(threadDescriptor: ChanDescriptor.ThreadDescriptor): GigglegridPlayer {
    return parsePlayer(client().api("GET", threadPath(threadDescriptor) + "player"))
  }

  suspend fun addToPlayer(threadDescriptor: ChanDescriptor.ThreadDescriptor, videoUrl: String) {
    val body = JsonObject()
    body.addProperty("url", videoUrl)

    client().api("POST", threadPath(threadDescriptor) + listOf("player", "items"), body = body)
  }

  suspend fun removeFromPlayer(threadDescriptor: ChanDescriptor.ThreadDescriptor, itemId: String) {
    client().api("DELETE", threadPath(threadDescriptor) + listOf("player", "items", itemId))
  }

  suspend fun voteToSkip(threadDescriptor: ChanDescriptor.ThreadDescriptor) {
    client().api("POST", threadPath(threadDescriptor) + listOf("player", "skip-vote"))
  }

  suspend fun report(postDescriptor: PostDescriptor, reason: String) {
    val body = JsonObject()
    body.addProperty("reason", reason.trim().take(MAX_REPORT_REASON_LENGTH))

    client().api("POST", postPath(postDescriptor) + "report", body = body, scope = "report")
  }

  suspend fun deletePost(postDescriptor: PostDescriptor): Boolean {
    return client().api("DELETE", postPath(postDescriptor)).boolean("deleted")
  }

  fun updatePoll(postDescriptor: PostDescriptor, poll: GigglegridPoll): GigglegridPostExtras {
    val chanDescriptor = postDescriptor.descriptor
    val updatedExtras = (extras[chanDescriptor]?.posts?.get(postDescriptor.postNo) ?: GigglegridPostExtras()).copy(poll = poll)

    extras.computeIfPresent(chanDescriptor) { _, cached ->
      cached.copy(posts = cached.posts + (postDescriptor.postNo to updatedExtras))
    }

    return updatedExtras
  }

  fun hasFreshPostExtras(chanDescriptor: ChanDescriptor, postNo: Long): Boolean {
    return extras[chanDescriptor]?.isFresh(postNo) == true
  }

  fun loadedPostExtras(chanDescriptor: ChanDescriptor, postNo: Long): GigglegridPostExtras? {
    return extras[chanDescriptor]?.posts?.get(postNo)
  }

  /**
   * [chanDescriptor] is either a thread or a catalog. All posts of it are loaded with one request.
   * */
  suspend fun postExtras(chanDescriptor: ChanDescriptor, postNo: Long): GigglegridPostExtras? {
    return extrasMutexes.getOrPut(chanDescriptor) { Mutex() }.withLock {
      extras[chanDescriptor]
        ?.takeIf { cached -> cached.isFresh(postNo) }
        ?.let { cached -> return@withLock cached.posts[postNo] }

      val posts = try {
        loadPostExtras(chanDescriptor)
      } catch (error: CancellationException) {
        throw error
      } catch (error: IOException) {
        Logger.error(TAG) { "Failed to load extras of $chanDescriptor: ${error.message}" }
        // Don't try again for every post
        extras[chanDescriptor]?.posts ?: emptyMap()
      }

      if (extras.size >= MAX_CACHED_EXTRAS) {
        extras.entries.minByOrNull { (_, cached) -> cached.loadedAt }?.let { (oldest, _) -> extras.remove(oldest) }
      }

      extras[chanDescriptor] = CachedExtras(posts, currentTime(), chanDescriptor.isCatalogDescriptor())
      return@withLock posts[postNo]
    }
  }

  // Reading must not tell the site who the reader is, own votes are loaded once a poll is opened
  private suspend fun loadPostExtras(chanDescriptor: ChanDescriptor): Map<Long, GigglegridPostExtras> {
    if (chanDescriptor is ChanDescriptor.ThreadDescriptor) {
      val json = client().api("GET", threadPath(chanDescriptor), maxResponseSize = MAX_POSTS_RESPONSE_SIZE, withCookies = false)
      return GigglegridPostExtras.parseThread(json)
    }

    val path = listOf("boards", chanDescriptor.boardCode(), "catalog")
    val json = client().api("GET", path, maxResponseSize = MAX_POSTS_RESPONSE_SIZE, withCookies = false)
    return GigglegridPostExtras.parseCatalog(json)
  }

  private fun parsePoll(postDescriptor: PostDescriptor, json: JsonObject): GigglegridPoll {
    return GigglegridPoll.parse(json.obj("poll"))
      ?.also { poll -> updatePoll(postDescriptor, poll) }
      ?: throw IOException("The site didn't send the poll")
  }

  private fun parsePlayer(json: JsonObject): GigglegridPlayer {
    return GigglegridPlayer.parse(json.obj("player"))
      ?: throw IOException("The site didn't send the playlist")
  }

  private fun postPath(postDescriptor: PostDescriptor): List<String> {
    return listOf("boards", postDescriptor.boardDescriptor().boardCode, "posts", postDescriptor.postNo.toString())
  }

  private fun threadPath(threadDescriptor: ChanDescriptor.ThreadDescriptor): List<String> {
    return listOf("boards", threadDescriptor.boardCode(), "threads", threadDescriptor.threadNo.toString())
  }

  // The user can change the domain
  private fun cacheKey(key: String): String = "${siteUrl().host}/$key"

  @Suppress("UNCHECKED_CAST")
  private suspend fun <T : Any> cached(key: String, load: suspend () -> T): T {
    val fullKey = cacheKey(key)

    return cacheMutex.withLock {
      cache[fullKey]
        ?.takeIf { cached -> currentTime() - cached.loadedAt < CACHE_TIME_MS }
        ?.let { cached -> return@withLock cached.value as T }

      return@withLock load().also { value -> cache[fullKey] = CachedValue(value, currentTime()) }
    }
  }

  private inner class CachedValue(val value: Any, val loadedAt: Long)

  private inner class CachedExtras(
    val posts: Map<Long, GigglegridPostExtras>,
    val loadedAt: Long,
    val isCatalog: Boolean
  ) {
    fun copy(posts: Map<Long, GigglegridPostExtras>) = CachedExtras(posts, loadedAt, isCatalog)

    fun isFresh(postNo: Long): Boolean {
      val age = currentTime() - loadedAt

      return when {
        isCatalog -> age < CATALOG_EXTRAS_CACHE_TIME_MS
        // The post was added after the last request
        !posts.containsKey(postNo) -> age < MISSING_POST_CACHE_TIME_MS
        else -> age < THREAD_EXTRAS_CACHE_TIME_MS
      }
    }
  }

  companion object {
    private const val TAG = "GigglegridFeatures"
    private const val GIFS_PER_PAGE = 24
    private const val MAX_QUERY_LENGTH = 100
    private const val MAX_REPORT_REASON_LENGTH = 500
    private const val MAX_CACHED_EXTRAS = 16
    private const val MAX_POSTS_RESPONSE_SIZE = 8L * 1024 * 1024
    private const val CACHE_TIME_MS = 10L * 60 * 1000
    private const val CATALOG_EXTRAS_CACHE_TIME_MS = 5L * 60 * 1000
    private const val THREAD_EXTRAS_CACHE_TIME_MS = 60L * 1000
    private const val MISSING_POST_CACHE_TIME_MS = 10L * 1000
  }
}
