package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * The parts of a new post that other sites don't have.
 * */
data class GigglegridPostDraft(
  val gifs: List<Gif> = emptyList(),
  val poll: Poll? = null,
  val voiceChat: VoiceChat? = null,
  val game: Game? = null
) {
  /**
   * The site accepts a post without any text and files when it has one of those.
   * */
  val canBePostedWithoutText: Boolean
    get() = gifs.isNotEmpty() || game != null

  fun toJsonFields(): Map<String, JsonElement> {
    val fields = linkedMapOf<String, JsonElement>()

    if (poll != null) {
      fields["poll"] = JsonObject().apply {
        addProperty("question", poll.question)
        add("options", JsonArray().also { array -> poll.options.forEach { option -> array.add(option) } })
        addProperty("multiple_choice", poll.multipleChoice)
        addProperty("results_visibility", poll.resultsVisibility.value)
        addProperty("duration_minutes", poll.durationMinutes)
        addProperty("min_posts", poll.minPosts)
      }
    }

    if (voiceChat != null) {
      fields["vc"] = JsonObject().apply {
        addProperty("title", voiceChat.title)
        addProperty("talk_mode", if (voiceChat.pushToTalk) "ptt" else "open")
      }
    }

    if (game != null) {
      fields["game"] = JsonObject().apply {
        addProperty("game_type", "riichi_mahjong")
        addProperty("title", game.title)
        addProperty("length", if (game.shortGame) "east" else "south")
        addProperty("red_fives", game.redFives)
      }
    }

    if (gifs.isNotEmpty()) {
      fields["gif_attachments"] = JsonArray().also { array ->
        gifs.forEach { gif ->
          array.add(
            JsonObject().apply {
              addProperty("provider", GigglegridGif.PROVIDER)
              addProperty("slug", gif.slug)
              addProperty("is_spoiler", gif.spoiler)
            }
          )
        }
      }
    }

    return fields
  }

  data class Gif(val slug: String, val title: String, val spoiler: Boolean = false)

  data class VoiceChat(val title: String, val pushToTalk: Boolean)

  data class Game(val title: String, val shortGame: Boolean, val redFives: Boolean)

  data class Poll(
    val question: String,
    val options: List<String>,
    val multipleChoice: Boolean = false,
    val resultsVisibility: ResultsVisibility = ResultsVisibility.Public,
    val durationMinutes: Int = 0,
    val minPosts: Int = 0
  )

  enum class ResultsVisibility(val value: String) {
    Public("public"),
    OnExpiry("on_expiry"),
    Hidden("hidden")
  }

  enum class PollError {
    NotEnoughOptions,
    BadDuration,
    DurationRequired,
    BadMinPosts
  }

  sealed class PollResult {
    data class Success(val poll: Poll) : PollResult()
    data class Failure(val error: PollError) : PollResult()
  }

  companion object {
    const val MAX_TITLE_LENGTH = 80
    const val MAX_QUESTION_LENGTH = 160
    const val MAX_OPTION_LENGTH = 80
    const val MIN_POLL_OPTIONS = 2
    const val MAX_POLL_OPTIONS = 10
    const val MAX_POLL_DURATION_MINUTES = 10_080
    const val MAX_POLL_MIN_POSTS = 500

    private val NO_DURATION = setOf("", "0", "none", "never", "unlimited")
    private val DURATION_REGEX = Regex("(?:(\\d+)d(?:ays?)?)?(?:(\\d+)h(?:(?:ou)?rs?)?)?(?:(\\d+)m(?:in(?:ute)?s?)?)?")

    fun createPoll(
      question: String,
      options: List<String>,
      multipleChoice: Boolean,
      resultsVisibility: ResultsVisibility,
      duration: String,
      minPosts: String
    ): PollResult {
      val actualOptions = options
        .map { option -> option.trim().take(MAX_OPTION_LENGTH) }
        .filter { option -> option.isNotEmpty() }
        .take(MAX_POLL_OPTIONS)
      val durationMinutes = parseDuration(duration)
      val minPostsCount = minPosts.trim().ifEmpty { "0" }.toIntOrNull()

      return when {
        actualOptions.size < MIN_POLL_OPTIONS -> PollResult.Failure(PollError.NotEnoughOptions)
        durationMinutes == null -> PollResult.Failure(PollError.BadDuration)
        resultsVisibility == ResultsVisibility.OnExpiry && durationMinutes <= 0 -> PollResult.Failure(PollError.DurationRequired)
        minPostsCount == null || minPostsCount !in 0..MAX_POLL_MIN_POSTS -> PollResult.Failure(PollError.BadMinPosts)
        else -> PollResult.Success(
          Poll(
            question = question.trim().take(MAX_QUESTION_LENGTH),
            options = actualOptions,
            multipleChoice = multipleChoice,
            resultsVisibility = resultsVisibility,
            durationMinutes = durationMinutes,
            minPosts = minPostsCount
          )
        )
      }
    }

    /**
     * @return null if [text] is not a duration that the site accepts, 0 if there is no time limit
     * */
    fun parseDuration(text: String): Int? {
      val duration = text.lowercase().filterNot { char -> char.isWhitespace() || char == ',' }
      if (duration in NO_DURATION) {
        return 0
      }

      val minutes = duration.toLongOrNull()
        ?: DURATION_REGEX.matchEntire(duration)?.groupValues?.drop(1)
          ?.map { value -> if (value.isEmpty()) 0L else value.toLongOrNull() ?: return null }
          ?.let { (days, hours, minutes) ->
            if (days > MAX_POLL_DURATION_MINUTES || hours > MAX_POLL_DURATION_MINUTES) {
              return null
            }

            return@let days * 24 * 60 + hours * 60 + minutes
          }
        ?: return null

      return minutes.takeIf { value -> value in 1..MAX_POLL_DURATION_MINUTES }?.toInt()
    }
  }
}
