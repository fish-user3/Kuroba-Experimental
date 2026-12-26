package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.array
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.boolean
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.long
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.obj
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.joda.time.format.ISODateTimeFormat

/**
 * What the site allows on a board. Everything that is missing in the response is considered to be turned off.
 * */
data class GigglegridBoardFeatures(
  val boardCode: String,
  val maxFiles: Int,
  val maxFileBytes: Long,
  val gifs: Boolean,
  val flags: Boolean,
  val geoFlag: Boolean,
  val geoFlagPick: Boolean,
  val maxFlags: Int,
  val polls: Boolean,
  val pollsOpOnly: Boolean,
  val voiceChat: Boolean,
  val voiceChatNeedsAccount: Boolean,
  val games: Boolean,
  val gamesNeedAccount: Boolean,
  val player: Boolean,
  val scoring: Boolean,
  val liveUpdates: Boolean
) {
  val hasFlagsToPick: Boolean
    get() = flags || geoFlag || geoFlagPick

  companion object {
    private const val MAX_BOARDS = 500

    fun parseBoards(json: JsonObject, gifPickerEnabled: Boolean, liveUpdates: Boolean = false): List<GigglegridBoardFeatures> {
      return json.array("boards").take(MAX_BOARDS).mapNotNull { board -> parse(board, gifPickerEnabled, liveUpdates) }
    }

    private fun parse(board: JsonObject, gifPickerEnabled: Boolean, liveUpdates: Boolean): GigglegridBoardFeatures? {
      val slug = board.string("slug")
        ?: return null

      return GigglegridBoardFeatures(
        boardCode = slug,
        maxFiles = board.long("max_files").coerceIn(0, 32).toInt(),
        maxFileBytes = board.long("max_file_bytes").coerceIn(0, 512L * 1024 * 1024),
        gifs = gifPickerEnabled,
        flags = board.boolean("enable_vrils"),
        geoFlag = board.boolean("enable_geo_flags"),
        geoFlagPick = board.boolean("enable_geo_country_pick"),
        maxFlags = board.long("max_vrils_per_post").coerceIn(1, 24).toInt(),
        polls = board.boolean("enable_polls"),
        pollsOpOnly = board.boolean("polls_op_only"),
        voiceChat = board.boolean("enable_thread_vc"),
        voiceChatNeedsAccount = board.boolean("vc_require_account"),
        games = board.boolean("enable_games"),
        gamesNeedAccount = board.boolean("games_require_account"),
        player = board.boolean("enable_sync_player"),
        scoring = board.boolean("enable_post_scoring"),
        liveUpdates = liveUpdates
      )
    }
  }
}

/**
 * An emote or a flag ("vril"): something with a [slug] that is sent to the site and an image hosted by the site.
 * */
data class GigglegridCatalogItem(val slug: String, val label: String, val imageUrl: HttpUrl?) {

  fun matches(query: String): Boolean {
    return query.isBlank()
      || slug.contains(query.trim(), ignoreCase = true)
      || label.contains(query.trim(), ignoreCase = true)
  }

  companion object {
    private const val CHARACTER_PREFIX = "character:"
    private const val LETTER_PREFIX = "letter:"
    private const val MAX_FLAGS_LENGTH = 512
    private const val MAX_ITEMS = 2000
    private const val MAX_LABEL_LENGTH = 100
    private val SLUG_REGEX = Regex("[A-Za-z0-9_:.-]{1,64}")
    private val IMAGE_PATH_REGEX = Regex("/(?:(?:emote|vril)/[0-9a-f]{64}|flags/[a-z]+/[A-Za-z0-9_/-]{1,64}\\.(?:png|svg|webp|gif))")

    fun parseEmotes(json: JsonObject, siteUrl: HttpUrl): List<GigglegridCatalogItem> {
      return parseList(json.array("emotes"), siteUrl).filter { emote -> emote.imageUrl != null }
    }

    fun parseFlags(json: JsonObject, siteUrl: HttpUrl): List<GigglegridCatalogItem> {
      return parseList(json.array("vrils"), siteUrl)
    }

    fun parseGeoFlags(json: JsonObject, siteUrl: HttpUrl): List<GigglegridCatalogItem> {
      val statePacks = json.array("state_packs").flatMap { pack -> pack.array("states") }
      return parseList(json.array("countries") + json.array("states") + statePacks, siteUrl)
    }

    /**
     * The site doesn't send them, they are the same everywhere.
     * */
    fun letterFlags(siteUrl: HttpUrl): List<GigglegridCatalogItem> {
      val letters = (('a'..'z') + ('0'..'9')).map { char -> char.toString() to char.uppercase() }
      val symbols = listOf("dot" to ".", "at" to "@", "lt" to "<", "gt" to ">", "space" to "\u2423")

      return (letters + symbols).map { (code, label) ->
        GigglegridCatalogItem(LETTER_PREFIX + code, label, siteUrl.resolve("/flags/letter/$code.png"))
      }
    }

    /**
     * The same flag can be added multiple times (letters make words) but there can be only one character.
     *
     * @return null if there are too many flags already
     * */
    fun addFlag(flags: List<String>, slug: String, maxFlags: Int): List<String>? {
      val otherFlags = if (slug.startsWith(CHARACTER_PREFIX)) {
        flags.filterNot { flag -> flag.startsWith(CHARACTER_PREFIX) }
      } else {
        flags
      }

      return (otherFlags + slug)
        .takeIf { newFlags -> newFlags.size <= maxFlags && newFlags.sumOf { flag -> flag.length + 1 } <= MAX_FLAGS_LENGTH }
    }

    private fun parseList(items: List<JsonObject>, siteUrl: HttpUrl): List<GigglegridCatalogItem> {
      return items.asSequence()
        .filter { item -> item.get("is_active") == null || item.boolean("is_active") }
        .mapNotNull { item ->
          val slug = item.string("slug")?.takeIf { slug -> SLUG_REGEX.matches(slug) }
            ?: return@mapNotNull null

          return@mapNotNull GigglegridCatalogItem(
            slug = slug,
            label = item.string("label").orEmpty().singleLine(MAX_LABEL_LENGTH).ifEmpty { slug },
            imageUrl = item.string("image_url")
              ?.takeIf { path -> IMAGE_PATH_REGEX.matches(path) }
              ?.let { path -> siteUrl.resolve(path) }
          )
        }
        .distinctBy { item -> item.slug }
        .take(MAX_ITEMS)
        .toList()
    }
  }
}

/**
 * The site gets the gifs of KLIPY through its own api, only the previews are loaded from KLIPY itself.
 * */
data class GigglegridGif(val slug: String, val title: String, val previewUrl: HttpUrl) {
  data class Page(val gifs: List<GigglegridGif>, val hasNext: Boolean)
  data class Category(val name: String, val searchTerm: String)

  companion object {
    const val PROVIDER = "klipy"
    private const val KLIPY_HOST = "klipy.com"
    private const val MAX_GIFS_PER_PAGE = 100
    private const val MAX_CATEGORIES = 100
    private const val MAX_TEXT_LENGTH = 160
    private val SLUG_REGEX = Regex("[A-Za-z0-9_-]{1,160}")

    fun parsePage(json: JsonObject): Page {
      val gifs = json.array("items").asSequence()
        .mapNotNull { item ->
          val slug = item.string("slug")?.takeIf { slug -> SLUG_REGEX.matches(slug) }
          val previewUrl = item.string("preview_url")?.toHttpUrlOrNull()?.takeIf { url -> isKlipyUrl(url) }

          if (slug == null || previewUrl == null || item.string("provider") != PROVIDER) {
            return@mapNotNull null
          }

          return@mapNotNull GigglegridGif(slug, item.string("title").orEmpty().singleLine(MAX_TEXT_LENGTH).ifEmpty { slug }, previewUrl)
        }
        .distinctBy { gif -> gif.slug }
        .take(MAX_GIFS_PER_PAGE)
        .toList()

      return Page(gifs, json.boolean("has_next"))
    }

    fun parseCategories(json: JsonObject): List<Category> {
      return json.array("categories").take(MAX_CATEGORIES).mapNotNull { category ->
        val searchTerm = category.string("search_term")?.take(MAX_TEXT_LENGTH)?.takeIf { it.isNotBlank() }
          ?: return@mapNotNull null

        return@mapNotNull Category(category.string("name")?.singleLine(MAX_TEXT_LENGTH) ?: searchTerm, searchTerm)
      }
    }

    private fun isKlipyUrl(url: HttpUrl): Boolean {
      return url.isHttps && url.port == 443 && (url.host == KLIPY_HOST || url.host.endsWith(".$KLIPY_HOST"))
    }
  }
}

data class GigglegridPoll(
  val question: String,
  val options: List<Option>,
  val totalVoters: Long,
  val totalVotes: Long,
  val multipleChoice: Boolean,
  val resultsVisible: Boolean,
  val resultsVisibility: String?,
  val minPosts: Long,
  val expiresAt: Long?,
  val isClosed: Boolean,
  val viewerChoices: Set<Int>,
  val isCreator: Boolean
) {
  val hasVoted: Boolean
    get() = viewerChoices.isNotEmpty()

  /**
   * The site only sends them to the one who has voted and [other] was received that way.
   * */
  fun withOwnVotesOf(other: GigglegridPoll?): GigglegridPoll {
    if (other == null || hasVoted) {
      return this
    }

    return copy(viewerChoices = other.viewerChoices, isCreator = isCreator || other.isCreator)
  }

  fun isClosedAt(now: Long): Boolean = isClosed || (expiresAt != null && expiresAt <= now)

  fun percentOf(option: Option): Int {
    val votes = options.sumOf { other -> other.count ?: 0L }
    if (votes <= 0L) {
      return 0
    }

    return (option.count.orZero().toDouble() / votes * 100).toInt().coerceIn(0, 100)
  }

  private fun Long?.orZero(): Long = this ?: 0L

  data class Option(val index: Int, val label: String, val count: Long?)

  companion object {
    private const val MAX_OPTIONS = 25
    private const val MAX_TEXT_LENGTH = 300

    fun parse(json: JsonObject?): GigglegridPoll? {
      if (json == null) {
        return null
      }

      val resultsVisible = json.boolean("results_visible")
      val isCreator = json.boolean("is_creator")

      val options = json.array("options").take(MAX_OPTIONS).mapNotNull { option ->
        val index = option.string("index")?.toIntOrNull()?.takeIf { index -> index in 0 until MAX_OPTIONS }
          ?: return@mapNotNull null

        return@mapNotNull Option(
          index = index,
          label = option.string("label").orEmpty().singleLine(MAX_TEXT_LENGTH),
          // The site shouldn't send the hidden ones, but if it does they aren't shown
          count = option.string("count")?.toLongOrNull()?.coerceAtLeast(0).takeIf { resultsVisible || isCreator }
        )
      }.distinctBy { option -> option.index }

      if (options.isEmpty()) {
        return null
      }

      val viewerChoices = json.get("viewer_choices")?.takeIf { element -> element.isJsonArray }?.asJsonArray
        ?.take(MAX_OPTIONS)
        ?.mapNotNull { choice -> choice.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() }
        ?.toSet()

      return GigglegridPoll(
        question = json.string("question").orEmpty().singleLine(MAX_TEXT_LENGTH),
        options = options,
        totalVoters = json.long("total_voters").coerceAtLeast(0),
        totalVotes = json.long("total_votes").coerceAtLeast(0),
        multipleChoice = json.boolean("multiple_choice"),
        resultsVisible = resultsVisible,
        resultsVisibility = json.string("results_visibility"),
        minPosts = json.long("min_posts").coerceAtLeast(0),
        expiresAt = json.string("expires_at")?.let { time -> parseTime(time) },
        isClosed = json.boolean("is_closed"),
        viewerChoices = viewerChoices ?: emptySet(),
        isCreator = isCreator
      )
    }
  }
}

data class GigglegridVoiceChat(
  val title: String,
  val status: String,
  val participants: Long,
  val maxParticipants: Long,
  val pushToTalk: Boolean
) {
  val isEnded: Boolean
    get() = status == "ended" || status == "finalizing"

  companion object {
    fun parse(json: JsonObject?): GigglegridVoiceChat? {
      val status = json.string("status")
        ?: return null

      return GigglegridVoiceChat(
        title = json.string("title").orEmpty().singleLine(80),
        status = status.take(32),
        participants = json.long("active_participants").coerceAtLeast(0),
        maxParticipants = json.long("max_participants").coerceAtLeast(0),
        pushToTalk = json.string("talk_mode") == "ptt"
      )
    }
  }
}

data class GigglegridGame(val title: String, val status: String?) {
  companion object {
    fun parse(json: JsonObject?): GigglegridGame? {
      if (json == null) {
        return null
      }

      return GigglegridGame(json.string("title").orEmpty().singleLine(80), json.string("status")?.take(32))
    }
  }
}

/**
 * The videos that everybody in the thread watches together ("ChinnyTube").
 * */
data class GigglegridPlayer(
  val enabled: Boolean,
  val needsAccount: Boolean,
  val canEnqueue: Boolean,
  val canVoteSkip: Boolean,
  val canControl: Boolean,
  val currentItemId: String?,
  val isPlaying: Boolean,
  val startedAt: Long?,
  val pausedPositionSec: Double,
  val loopPlaylist: Boolean,
  val serverNow: Long?,
  val skipVotes: Long,
  val skipThreshold: Long,
  val votedToSkip: Boolean,
  val items: List<Item>
) {
  val currentItem: Item?
    get() = items.firstOrNull { item -> item.id == currentItemId }

  /**
   * @param now the time of the server
   * */
  fun positionSecAt(now: Long): Double {
    val playedSec = if (isPlaying && startedAt != null) (now - startedAt) / 1000.0 else 0.0
    val position = (pausedPositionSec + playedSec).coerceAtLeast(0.0)
    val durationSec = currentItem?.durationSec ?: 0L

    return if (durationSec > 0L) position.coerceAtMost(durationSec.toDouble()) else position
  }

  /**
   * Events are the same for everybody, so they don't have what this user can do.
   * */
  fun updatedBy(event: GigglegridPlayer): GigglegridPlayer {
    val removableIds = items.filter { item -> item.canRemove }.map { item -> item.id }.toSet()

    return event.copy(
      enabled = enabled,
      needsAccount = needsAccount,
      canEnqueue = canEnqueue,
      canControl = canControl,
      canVoteSkip = canVoteSkip,
      votedToSkip = votedToSkip && currentItemId == event.currentItemId,
      items = event.items.map { item -> item.copy(canRemove = item.id in removableIds) }
    )
  }

  /**
   * What can be done with the player when [canControl] is true.
   * */
  sealed class Control(val action: String) {
    data object Play : Control("play")
    data object Pause : Control("pause")
    data object Next : Control("next")
    data object Previous : Control("prev")
    data object Clear : Control("clear")
    data class Seek(val positionSec: Double) : Control("seek")
    data class Select(val itemId: String) : Control("select")
    data class Loop(val enabled: Boolean) : Control("toggle_loop")

    fun toJson(): JsonObject {
      val json = JsonObject()
      json.addProperty("action", action)

      when (this) {
        is Seek -> json.addProperty("position_sec", positionSec.coerceAtLeast(0.0))
        is Select -> json.addProperty("item_id", itemId)
        is Loop -> json.addProperty("loop", enabled)
        else -> Unit
      }

      return json
    }
  }

  data class Item(val id: String, val youtubeId: String, val title: String, val durationSec: Long, val canRemove: Boolean) {
    val url: String
      get() = "https://www.youtube.com/watch?v=$youtubeId"
  }

  companion object {
    private const val MAX_ITEMS = 200
    private val YOUTUBE_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")
    private val ITEM_ID_REGEX = Regex("[A-Za-z0-9-]{1,64}")

    fun parse(json: JsonObject?): GigglegridPlayer? {
      if (json == null) {
        return null
      }

      return GigglegridPlayer(
        enabled = json.boolean("enabled"),
        needsAccount = json.boolean("require_account"),
        canEnqueue = json.boolean("can_enqueue"),
        canVoteSkip = json.boolean("can_vote_skip"),
        canControl = json.boolean("can_control"),
        currentItemId = json.string("current_item_id"),
        isPlaying = json.boolean("is_playing"),
        startedAt = json.string("started_at")?.let { time -> parseTime(time) },
        pausedPositionSec = json.string("paused_position_sec")?.toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
        loopPlaylist = json.boolean("loop_playlist"),
        serverNow = json.long("server_now_ms").takeIf { time -> time > 0L },
        skipVotes = json.long("skip_votes").coerceAtLeast(0),
        skipThreshold = json.long("skip_threshold").coerceAtLeast(0),
        votedToSkip = json.boolean("viewer_voted_skip"),
        items = json.array("items").take(MAX_ITEMS).mapNotNull { item ->
          val id = item.string("id")?.takeIf { id -> ITEM_ID_REGEX.matches(id) }
          val youtubeId = item.string("youtube_id")?.takeIf { id -> YOUTUBE_ID_REGEX.matches(id) }
          if (id == null || youtubeId == null) {
            return@mapNotNull null
          }

          return@mapNotNull Item(
            id = id,
            youtubeId = youtubeId,
            title = item.string("title").orEmpty().singleLine(200).ifEmpty { youtubeId },
            durationSec = item.long("duration_sec").coerceAtLeast(0),
            canRemove = item.boolean("can_remove")
          )
        }
      )
    }
  }
}

/**
 * Everything that is attached to a post but is missing in the 4chan compatible api.
 * */
data class GigglegridPostExtras(
  val poll: GigglegridPoll? = null,
  val voiceChat: GigglegridVoiceChat? = null,
  val game: GigglegridGame? = null,
  val score: Long? = null,
  val playerTitle: String? = null
) {
  val isEmpty: Boolean
    get() = poll == null && voiceChat == null && game == null && score == null && playerTitle == null

  companion object {
    private const val MAX_POSTS = 20_000

    fun parseThread(json: JsonObject): Map<Long, GigglegridPostExtras> {
      val thread = json.obj("thread")

      return json.array("posts").take(MAX_POSTS).mapNotNull { post ->
        val postNo = post.long("post_no").takeIf { postNo -> postNo > 0L }
          ?: return@mapNotNull null

        return@mapNotNull postNo to parsePost(post, thread)
      }.toMap()
    }

    fun parsePost(post: JsonObject, thread: JsonObject?): GigglegridPostExtras {
      return GigglegridPostExtras(
        poll = GigglegridPoll.parse(post.obj("poll")),
        voiceChat = GigglegridVoiceChat.parse(post.obj("vc")),
        game = GigglegridGame.parse(post.obj("game")),
        score = post.string("score")?.toLongOrNull(),
        playerTitle = if (post.boolean("is_op")) playerTitle(thread) else null
      )
    }

    fun parseCatalog(json: JsonObject): Map<Long, GigglegridPostExtras> {
      return json.array("threads").take(MAX_POSTS).mapNotNull { thread ->
        val threadNo = thread.long("thread_no").takeIf { threadNo -> threadNo > 0L }
          ?: return@mapNotNull null

        val voiceChat = if (thread.boolean("has_active_vc")) {
          GigglegridVoiceChat(
            title = thread.string("active_vc_title").orEmpty().singleLine(80),
            status = "live",
            participants = thread.long("active_vc_participants").coerceAtLeast(0),
            maxParticipants = 0L,
            pushToTalk = false
          )
        } else {
          null
        }

        return@mapNotNull threadNo to GigglegridPostExtras(
          poll = GigglegridPoll.parse(thread.obj("op_poll")),
          voiceChat = voiceChat,
          playerTitle = playerTitle(thread)
        )
      }.toMap()
    }

    private fun playerTitle(thread: JsonObject?): String? {
      if (!thread.boolean("has_active_player")) {
        return null
      }

      return thread.string("active_player_title").orEmpty().singleLine(200)
    }
  }
}

internal fun parseTime(time: String): Long? {
  return try {
    ISODateTimeFormat.dateTimeParser().parseMillis(time)
  } catch (ignored: IllegalArgumentException) {
    null
  }
}

private val WHITESPACES_REGEX = Regex(
  "[\\s\\p{Cntrl}\\u00AD\\u034F\\u061C\\u115F\\u1160\\u17B4\\u17B5\\u180E\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2069" +
    "\\u3164\\uFEFF\\uFFA0\\x{E0000}-\\x{E007F}]+"
)

internal fun String.singleLine(maxLength: Int): String {
  return take(maxLength).replace(WHITESPACES_REGEX, " ").trim()
}
