package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostDraft
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeCheckbox
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString

/**
 * Edits something that is attached to the post that is being written.
 * */
abstract class GigglegridComposerController<T : Any>(
  context: Context,
  protected val initialValue: T?,
  private val onChanged: (T?) -> Unit
) : GigglegridDialogController(context) {

  /**
   * @return null if there is something wrong with what the user has entered
   * */
  protected abstract fun createValue(): T?

  @Composable
  protected abstract fun ColumnScope.BuildFields()

  @Composable
  final override fun ColumnScope.BuildDialogContent() {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(weight = 1f, fill = false)
        .verticalScroll(rememberScrollState())
    ) {
      BuildFields()
    }

    Row(modifier = Modifier.align(Alignment.End)) {
      if (initialValue != null) {
        KurobaComposeTextBarButton(
          text = getString(R.string.remove),
          onClick = {
            onChanged(null)
            pop()
          }
        )
      }

      KurobaComposeTextBarButton(
        text = getString(if (initialValue != null) R.string.save else R.string.add),
        onClick = {
          createValue()?.let { value ->
            onChanged(value)
            pop()
          }
        }
      )
    }
  }

  @Composable
  protected fun BuildDescription(text: String) {
    KurobaComposeText(text = text, color = LocalChanTheme.current.textColorSecondaryCompose, fontSize = 12.ktu)
  }
}

class GigglegridPollComposerController(
  context: Context,
  initialValue: GigglegridPostDraft.Poll?,
  onChanged: (GigglegridPostDraft.Poll?) -> Unit
) : GigglegridComposerController<GigglegridPostDraft.Poll>(context, initialValue, onChanged) {
  private var question by mutableStateOf(initialValue?.question.orEmpty())
  private val options = mutableStateListOf<String>()
  private var multipleChoice by mutableStateOf(initialValue?.multipleChoice == true)
  private var resultsVisibility by mutableStateOf(initialValue?.resultsVisibility ?: GigglegridPostDraft.ResultsVisibility.Public)
  private var duration by mutableStateOf(initialValue?.durationMinutes?.takeIf { it > 0 }?.toString().orEmpty())
  private var minPosts by mutableStateOf(initialValue?.minPosts?.takeIf { it > 0 }?.toString().orEmpty())

  override val title: String = getString(R.string.gigglegrid_poll)

  init {
    options += initialValue?.options.orEmpty()
    while (options.size < GigglegridPostDraft.MIN_POLL_OPTIONS) {
      options += ""
    }
  }

  override fun createValue(): GigglegridPostDraft.Poll? {
    val result = GigglegridPostDraft.createPoll(question, options, multipleChoice, resultsVisibility, duration, minPosts)

    return when (result) {
      is GigglegridPostDraft.PollResult.Success -> result.poll
      is GigglegridPostDraft.PollResult.Failure -> {
        val message = when (result.error) {
          GigglegridPostDraft.PollError.NotEnoughOptions -> R.string.gigglegrid_poll_not_enough_options
          GigglegridPostDraft.PollError.BadDuration -> R.string.gigglegrid_poll_bad_duration
          GigglegridPostDraft.PollError.DurationRequired -> R.string.gigglegrid_poll_duration_required
          GigglegridPostDraft.PollError.BadMinPosts -> R.string.gigglegrid_poll_bad_min_posts
        }

        showErrorToast(message)
        null
      }
    }
  }

  @Composable
  override fun ColumnScope.BuildFields() {
    GigglegridTextField(
      value = question,
      label = getString(R.string.gigglegrid_poll_question),
      maxLength = GigglegridPostDraft.MAX_QUESTION_LENGTH,
      onValueChange = { question = it }
    )

    options.forEachIndexed { index, option ->
      GigglegridTextField(
        value = option,
        label = getString(R.string.gigglegrid_poll_option, index + 1),
        maxLength = GigglegridPostDraft.MAX_OPTION_LENGTH,
        onValueChange = { options[index] = it }
      )
    }

    if (options.size < GigglegridPostDraft.MAX_POLL_OPTIONS) {
      KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_poll_add_option), onClick = { options += "" })
    }

    KurobaComposeCheckbox(
      currentlyChecked = multipleChoice,
      onCheckChanged = { multipleChoice = it },
      text = getString(R.string.gigglegrid_poll_multiple_choice)
    )

    BuildDescription(getString(R.string.gigglegrid_poll_results))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      GigglegridPostDraft.ResultsVisibility.entries.forEach { visibility ->
        val text = when (visibility) {
          GigglegridPostDraft.ResultsVisibility.Public -> R.string.gigglegrid_poll_results_public
          GigglegridPostDraft.ResultsVisibility.OnExpiry -> R.string.gigglegrid_poll_results_on_expiry
          GigglegridPostDraft.ResultsVisibility.Hidden -> R.string.gigglegrid_poll_results_hidden
        }

        GigglegridChip(
          text = getString(text),
          selected = visibility == resultsVisibility,
          onClick = { resultsVisibility = visibility }
        )
      }
    }

    GigglegridTextField(
      value = duration,
      label = getString(R.string.gigglegrid_poll_duration),
      maxLength = 32,
      onValueChange = { duration = it }
    )
    GigglegridTextField(
      value = minPosts,
      label = getString(R.string.gigglegrid_poll_min_posts),
      maxLength = 4,
      keyboardType = KeyboardType.Number,
      onValueChange = { minPosts = it }
    )
  }
}

class GigglegridVoiceChatComposerController(
  context: Context,
  initialValue: GigglegridPostDraft.VoiceChat?,
  onChanged: (GigglegridPostDraft.VoiceChat?) -> Unit
) : GigglegridComposerController<GigglegridPostDraft.VoiceChat>(context, initialValue, onChanged) {
  private var chatTitle by mutableStateOf(initialValue?.title.orEmpty())
  private var pushToTalk by mutableStateOf(initialValue?.pushToTalk == true)

  override val title: String = getString(R.string.gigglegrid_voice_chat)

  override fun createValue() = GigglegridPostDraft.VoiceChat(chatTitle.trim(), pushToTalk)

  @Composable
  override fun ColumnScope.BuildFields() {
    BuildDescription(getString(R.string.gigglegrid_voice_chat_description))
    GigglegridTextField(
      value = chatTitle,
      label = getString(R.string.gigglegrid_title),
      maxLength = GigglegridPostDraft.MAX_TITLE_LENGTH,
      onValueChange = { chatTitle = it }
    )
    KurobaComposeCheckbox(
      currentlyChecked = pushToTalk,
      onCheckChanged = { pushToTalk = it },
      text = getString(R.string.gigglegrid_voice_chat_push_to_talk)
    )
  }
}

class GigglegridGameComposerController(
  context: Context,
  initialValue: GigglegridPostDraft.Game?,
  onChanged: (GigglegridPostDraft.Game?) -> Unit
) : GigglegridComposerController<GigglegridPostDraft.Game>(context, initialValue, onChanged) {
  private var gameTitle by mutableStateOf(initialValue?.title.orEmpty())
  private var shortGame by mutableStateOf(initialValue?.shortGame ?: true)
  private var redFives by mutableStateOf(initialValue?.redFives ?: true)

  override val title: String = getString(R.string.gigglegrid_game)

  override fun createValue() = GigglegridPostDraft.Game(gameTitle.trim(), shortGame, redFives)

  @Composable
  override fun ColumnScope.BuildFields() {
    BuildDescription(getString(R.string.gigglegrid_game_description))
    GigglegridTextField(
      value = gameTitle,
      label = getString(R.string.gigglegrid_title),
      maxLength = GigglegridPostDraft.MAX_TITLE_LENGTH,
      onValueChange = { gameTitle = it }
    )
    KurobaComposeCheckbox(
      currentlyChecked = shortGame,
      onCheckChanged = { shortGame = it },
      text = getString(R.string.gigglegrid_game_short)
    )
    KurobaComposeCheckbox(
      currentlyChecked = redFives,
      onCheckChanged = { redFives = it },
      text = getString(R.string.gigglegrid_game_red_fives)
    )
  }
}
