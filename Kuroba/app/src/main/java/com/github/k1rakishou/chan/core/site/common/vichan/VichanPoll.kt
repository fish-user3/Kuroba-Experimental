package com.github.k1rakishou.chan.core.site.common.vichan

/**
 * The text of the post is the question
 *
 * @param expires is only understood by the site
 * */
data class VichanPoll(
  val choices: List<String>,
  val multipleChoice: Boolean = false,
  val hideResults: Boolean = false,
  val revealOnExpiration: Boolean = false,
  val expires: String = ""
) {
  // Names of the inputs of the site
  val checkboxes: Map<String, Boolean>
    get() = mapOf(
      "poll-multiple-choice" to multipleChoice,
      "poll-hide-results" to hideResults,
      "poll-reveal-on-expiration" to revealOnExpiration
    )

  companion object {
    const val MIN_CHOICES = 2
    const val MAX_CHOICES = 20
    const val MAX_TEXT_LENGTH = 100

    /**
     * @return null if there are not enough choices
     * */
    fun create(
      choices: List<String>,
      multipleChoice: Boolean,
      hideResults: Boolean,
      revealOnExpiration: Boolean,
      expires: String
    ): VichanPoll? {
      val usedChoices = choices.map { choice -> choice.trim() }.filter { choice -> choice.isNotEmpty() }
      if (usedChoices.size < MIN_CHOICES) {
        return null
      }

      return VichanPoll(usedChoices, multipleChoice, hideResults, revealOnExpiration, expires.trim())
    }
  }
}
