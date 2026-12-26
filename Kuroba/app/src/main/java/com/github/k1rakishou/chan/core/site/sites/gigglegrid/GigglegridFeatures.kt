package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.archive.NativeArchivePostList
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.search.GigglegridSearchParams
import com.github.k1rakishou.chan.core.site.sites.search.SearchResult
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Everything the site has besides plain text and files: emotes, gifs, flags, polls, voice chats, the shared player...
 * */
class GigglegridFeatures(
  private val siteUrl: () -> HttpUrl,
  private val client: () -> GigglegridPostingClient,
  val ownVotes: GigglegridOwnVotes,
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

  private val _threadEvents = MutableSharedFlow<Pair<ChanDescriptor.ThreadDescriptor, GigglegridThreadEvent>>(
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )

  /**
   * Events of the thread that is on the screen.
   * */
  val threadEvents: SharedFlow<Pair<ChanDescriptor.ThreadDescriptor, GigglegridThreadEvent>> = _threadEvents.asSharedFlow()

  private val _listenedThread = MutableStateFlow<ChanDescriptor.ThreadDescriptor?>(null)

  /**
   * The thread whose events are being received at the moment.
   * */
  val listenedThread: StateFlow<ChanDescriptor.ThreadDescriptor?> = _listenedThread.asStateFlow()

  private val _postsVotedFor = MutableSharedFlow<PostDescriptor>(
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )
  val postsVotedFor: SharedFlow<PostDescriptor> = _postsVotedFor.asSharedFlow()

  suspend fun onPosted(chanDescriptor: ChanDescriptor, comment: String) {
    postDrafts[chanDescriptor]?.let { draft -> draft.value = GigglegridPostDraft() }

    if (chanDescriptor is ChanDescriptor.ThreadDescriptor) {
      ownVotes.onPosted(chanDescriptor, comment)
        .forEach { postNo -> _postsVotedFor.emit(PostDescriptor.create(chanDescriptor, postNo)) }
    }
  }

  /**
   * @return those of the [hashes] that the site already has the files of
   * */
  suspend fun findUploadedFiles(hashes: List<String>): Set<String> {
    if (hashes.isEmpty()) {
      return emptySet()
    }

    val body = JsonObject()
    body.add("hashes", JsonArray().also { array -> hashes.distinct().take(MAX_HASHES).forEach { hash -> array.add(hash) } })

    val json = try {
      client().api("POST", listOf("media", "check"), body = body)
    } catch (error: IOException) {
      // They will be uploaded again, that's all
      Logger.error(TAG) { "Failed to check hashes of files: ${error.message}" }
      return emptySet()
    }

    return json.get("existing")?.takeIf { element -> element.isJsonArray }?.asJsonArray?.toList().orEmpty()
      .take(MAX_HASHES)
      .mapNotNull { hash -> hash.takeIf { it.isJsonPrimitive }?.asString?.lowercase() }
      .filter { hash -> hash in hashes }
      .toSet()
  }

  /**
   * Listens for the changes of the thread until it's cancelled or the site refuses to send them.
   * */
  suspend fun listenForThreadEvents(threadDescriptor: ChanDescriptor.ThreadDescriptor) {
    var failures = 0

    while (failures < MAX_EVENT_STREAM_FAILURES) {
      val startedAt = currentTime()
      var refused = false

      client().eventStream(threadPath(threadDescriptor) + "events")
        .mapNotNull { event ->
          if (event.name == "connected") {
            return@mapNotNull GigglegridThreadEvent.Connected
          }

          return@mapNotNull GigglegridPostingClient.parseJsonObject(event.data)?.let { json -> GigglegridThreadEvent.parse(json) }
        }
        .flowOn(Dispatchers.IO)
        .catch { error ->
          if (error !is IOException) {
            throw error
          }

          Logger.error(TAG) { "Lost the events of $threadDescriptor: ${error.message}" }
          refused = error is GigglegridPostingClient.EventStreamRefusedException && error.code in 400..499 && error.code != 429
        }
        .onCompletion { _listenedThread.compareAndSet(threadDescriptor, null) }
        .collect { event ->
          _listenedThread.value = threadDescriptor
          updateExtras(threadDescriptor, event)
          _threadEvents.emit(threadDescriptor to event)
        }

      if (refused) {
        return
      }

      failures = if (currentTime() - startedAt >= STABLE_CONNECTION_MS) 0 else failures + 1
      delay(eventStreamRetryDelay(failures))
    }
  }

  private fun updateExtras(threadDescriptor: ChanDescriptor.ThreadDescriptor, event: GigglegridThreadEvent) {
    when (event) {
      is GigglegridThreadEvent.PostsChanged -> if (event.postNo != null && event.extras != null) {
        updateExtras(threadDescriptor, event.postNo) { old ->
          event.extras.copy(poll = event.extras.poll?.withOwnVotesOf(old.poll), playerTitle = old.playerTitle)
        }
      }
      is GigglegridThreadEvent.PollUpdated -> updateExtras(threadDescriptor, event.postNo) { old ->
        old.copy(poll = old.poll?.let { poll -> event.applyTo(poll) })
      }
      is GigglegridThreadEvent.VoiceChatUpdated -> updateExtras(threadDescriptor, event.postNo) { old ->
        old.copy(voiceChat = event.voiceChat)
      }
      is GigglegridThreadEvent.GameUpdated -> updateExtras(threadDescriptor, event.postNo) { old -> old.copy(game = event.game) }
      is GigglegridThreadEvent.PlayerUpdated -> updateExtras(threadDescriptor, threadDescriptor.threadNo) { old ->
        old.copy(playerTitle = event.player.currentItem?.title)
      }
      GigglegridThreadEvent.Connected -> Unit
    }
  }

  private fun updateExtras(chanDescriptor: ChanDescriptor, postNo: Long, update: (GigglegridPostExtras) -> GigglegridPostExtras) {
    extras.computeIfPresent(chanDescriptor) { _, cached ->
      if (postNo !in cached.posts && cached.posts.size >= MAX_POSTS_WITH_EXTRAS) {
        return@computeIfPresent cached
      }

      cached.copy(posts = cached.posts + (postNo to update(cached.posts[postNo] ?: GigglegridPostExtras())))
    }
  }

  suspend fun boardFeatures(boardCode: String): GigglegridBoardFeatures? {
    val boards = cached("boards") {
      val siteConfig = client().api("GET", listOf("site-config"), withCookies = false)

      return@cached GigglegridBoardFeatures.parseBoards(
        json = client().api("GET", listOf("boards"), withCookies = false),
        gifPickerEnabled = siteConfig.boolean("gif_picker_enabled"),
        liveUpdates = siteConfig.boolean("live_updates_enabled")
      )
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

  suspend fun controlPlayer(threadDescriptor: ChanDescriptor.ThreadDescriptor, control: GigglegridPlayer.Control): GigglegridPlayer {
    val path = threadPath(threadDescriptor) + listOf("player", "control")
    return parsePlayer(client().api("POST", path, body = control.toJson()))
  }

  /**
   * Everybody who watches the video tells that it has ended, the site switches to the next one only once. The site doesn't
   * have to know who it was.
   * */
  suspend fun advancePlayer(threadDescriptor: ChanDescriptor.ThreadDescriptor, endedItemId: String): GigglegridPlayer {
    val body = JsonObject()
    body.addProperty("expected_item_id", endedItemId)

    val path = threadPath(threadDescriptor) + listOf("player", "advance")
    return parsePlayer(client().api("POST", path, body = body, withCookies = false))
  }

  /**
   * Nobody hears the user until the microphone is turned on.
   * */
  suspend fun joinVoiceChat(threadDescriptor: ChanDescriptor.ThreadDescriptor): GigglegridVoiceChatRoom.Ticket {
    val body = JsonObject()
    body.addProperty("listen_only", true)
    body.addProperty("stealth", false)

    val json = client().api("POST", threadPath(threadDescriptor) + listOf("vc", "join"), body = body, scope = "vc_join")
    return GigglegridVoiceChatRoom.Ticket.parse(json, siteUrl())
      ?: throw IOException("The site didn't let into the voice chat")
  }

  suspend fun connectToVoiceChat(ticket: GigglegridVoiceChatRoom.Ticket, listener: WebSocketListener): WebSocket {
    return client().openWebSocket(ticket.url, listener)
  }

  suspend fun moderateVoiceChat(
    threadDescriptor: ChanDescriptor.ThreadDescriptor,
    moderation: GigglegridVoiceChatRoom.Moderation
  ) {
    client().api("POST", threadPath(threadDescriptor) + listOf("vc", "moderate"), body = moderation.toJson())
  }

  suspend fun mahjong(postDescriptor: PostDescriptor): GigglegridMahjong {
    return parseMahjong(client().api("GET", gamePath(postDescriptor)))
  }

  /**
   * Every change of the table. The cookies are needed to see your own tiles.
   * */
  fun mahjongEvents(postDescriptor: PostDescriptor): Flow<GigglegridMahjong> {
    return client().eventStream(gamePath(postDescriptor) + "events", withCookies = true)
      .filter { event -> event.name == "state" }
      .mapNotNull { event -> GigglegridMahjong.parse(GigglegridPostingClient.parseJsonObject(event.data)) }
      .flowOn(Dispatchers.IO)
  }

  suspend fun joinMahjong(postDescriptor: PostDescriptor): GigglegridMahjong {
    val path = gamePath(postDescriptor) + "join"
    return parseMahjong(client().api("POST", path, body = JsonObject(), scope = "game_join"))
  }

  suspend fun leaveMahjong(postDescriptor: PostDescriptor): GigglegridMahjong {
    return parseMahjong(client().api("POST", gamePath(postDescriptor) + "leave"))
  }

  /**
   * Bots take the empty seats.
   * */
  suspend fun startMahjong(postDescriptor: PostDescriptor): GigglegridMahjong {
    val body = JsonObject()
    body.addProperty("fill_bots", true)
    return parseMahjong(client().api("POST", gamePath(postDescriptor) + "start", body = body))
  }

  suspend fun endMahjong(postDescriptor: PostDescriptor): GigglegridMahjong {
    return parseMahjong(client().api("POST", gamePath(postDescriptor) + "end"))
  }

  suspend fun moveMahjong(postDescriptor: PostDescriptor, move: GigglegridMahjong.Move): GigglegridMahjong {
    return parseMahjong(client().api("POST", gamePath(postDescriptor) + "action", body = move.toJson()))
  }

  private fun gamePath(postDescriptor: PostDescriptor): List<String> {
    return listOf("boards", postDescriptor.boardDescriptor().boardCode, "posts", postDescriptor.postNo.toString(), "game")
  }

  private fun parseMahjong(json: JsonObject): GigglegridMahjong {
    return GigglegridMahjong.parse(json.obj("state"))
      ?: throw IOException("The site didn't send the table")
  }

  suspend fun archive(boardDescriptor: BoardDescriptor, page: Int): NativeArchivePostList {
    val json = client().api(
      method = "GET",
      path = listOf("boards", boardDescriptor.boardCode, "archive"),
      query = mapOf("page" to page.toString()),
      withCookies = false
    )
    return GigglegridSearch.parseArchive(json, page)
  }

  suspend fun search(searchParams: GigglegridSearchParams): SearchResult.Success {
    val query = buildMap {
      put("q", searchParams.query.trim())
      searchParams.boardCode?.let { boardCode -> put("boards", boardCode) }
      if (searchParams.getCurrentPage() > 1) {
        put("page", searchParams.getCurrentPage().toString())
      }
    }

    val json = client().api("GET", listOf("search"), query, scope = "search", maxResponseSize = MAX_POSTS_RESPONSE_SIZE)
    return GigglegridSearch.parseSearchResult(json, searchParams, siteUrl())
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

    updateExtras(chanDescriptor, postDescriptor.postNo) { updatedExtras }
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
      val oldPosts = extras[chanDescriptor]?.posts.orEmpty()
      return GigglegridPostExtras.parseThread(json).mapValues { (postNo, postExtras) ->
        postExtras.copy(poll = postExtras.poll?.withOwnVotesOf(oldPosts[postNo]?.poll))
      }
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
    private const val MAX_POSTS_WITH_EXTRAS = 5000
    private const val GIFS_PER_PAGE = 24
    private const val MAX_QUERY_LENGTH = 100
    private const val MAX_REPORT_REASON_LENGTH = 500
    private const val MAX_CACHED_EXTRAS = 16
    private const val MAX_HASHES = 16
    private const val MAX_EVENT_STREAM_FAILURES = 12
    private const val STABLE_CONNECTION_MS = 20_000L
    private const val MIN_RETRY_DELAY_MS = 1_000L
    private const val MAX_RETRY_DELAY_MS = 30_000L
    private const val MAX_POSTS_RESPONSE_SIZE = 8L * 1024 * 1024
    private const val CACHE_TIME_MS = 10L * 60 * 1000
    private const val CATALOG_EXTRAS_CACHE_TIME_MS = 5L * 60 * 1000
    private const val THREAD_EXTRAS_CACHE_TIME_MS = 60L * 1000
    private const val MISSING_POST_CACHE_TIME_MS = 10L * 1000

    // Everybody would come back at the same moment without the random part
    internal fun eventStreamRetryDelay(failures: Int): Long {
      val delay = (MIN_RETRY_DELAY_MS shl failures.coerceIn(0, 5)).coerceAtMost(MAX_RETRY_DELAY_MS)
      return delay / 2 + Random.nextLong(delay / 2 + 1)
    }
  }
}
