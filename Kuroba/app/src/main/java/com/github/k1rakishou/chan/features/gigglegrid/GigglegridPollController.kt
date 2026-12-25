package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPoll
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.model.data.descriptor.PostDescriptor

class GigglegridPollController(
  context: Context,
  private val features: GigglegridFeatures,
  private val postDescriptor: PostDescriptor,
  private val solveCaptcha: (onFinished: (Boolean) -> Unit) -> Unit,
  private val onPollUpdated: () -> Unit
) : GigglegridDialogController(context) {
  private var poll by mutableStateOf<GigglegridPoll?>(null)
  private var choices by mutableStateOf<Set<Int>>(emptySet())
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)

  override val title: String = getString(R.string.gigglegrid_poll)

  override fun onCreate() {
    super.onCreate()
    load()
  }

  private fun load() = request { features.poll(postDescriptor) }

  private fun vote(canSolveCaptcha: Boolean = true) {
    val currentChoices = choices
    if (currentChoices.isEmpty()) {
      return
    }

    request(
      onPassRequired = {
        if (canSolveCaptcha) {
          solveCaptcha { success -> if (success) vote(canSolveCaptcha = false) }
        }
      },
      block = { features.vote(postDescriptor, currentChoices) }
    )
  }

  private fun request(onPassRequired: () -> Unit = {}, block: suspend () -> GigglegridPoll) {
    if (isLoading) {
      return
    }

    isLoading = true
    error = null

    launchCatching(onError = { throwable ->
      isLoading = false
      error = throwable.errorMessageOrClassName()

      if (throwable is GigglegridPostingClient.ApiException && throwable.isPassRequired) {
        onPassRequired()
      }
    }) {
      poll = block()
      isLoading = false
      onPollUpdated()
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val currentPoll = poll
    if (currentPoll == null) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { load() }
      )
      return
    }

    val now = System.currentTimeMillis()
    val isClosed = currentPoll.isClosedAt(now)
    val canVote = !isClosed && !currentPoll.hasVoted

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .weight(weight = 1f, fill = false)
        .verticalScroll(rememberScrollState())
    ) {
      if (currentPoll.question.isNotEmpty()) {
        KurobaComposeText(
          modifier = Modifier.padding(4.dp),
          text = currentPoll.question,
          fontWeight = FontWeight.SemiBold
        )
      }

      currentPoll.options.forEach { option -> BuildOption(currentPoll, option, canVote) }

      KurobaComposeText(
        modifier = Modifier.padding(4.dp),
        text = GigglegridPostExtrasText.pollStatus(appResources, currentPoll, now),
        color = LocalChanTheme.current.textColorSecondaryCompose,
        fontSize = 12.ktu
      )

      if (!isClosed && currentPoll.expiresAt != null) {
        BuildNote(
          getString(
            R.string.gigglegrid_poll_ends,
            DateUtils.getRelativeTimeSpanString(currentPoll.expiresAt, now, DateUtils.MINUTE_IN_MILLIS)
          )
        )
      }
      if (canVote && currentPoll.minPosts > 0) {
        BuildNote(getString(R.string.gigglegrid_poll_posts_required, currentPoll.minPosts))
      }
      error?.let { message -> BuildNote(message, isError = true) }
    }

    Row(modifier = Modifier.align(Alignment.End)) {
      if (currentPoll.isCreator && !currentPoll.resultsVisible) {
        KurobaComposeTextBarButton(
          enabled = !isLoading,
          text = getString(R.string.gigglegrid_poll_reveal),
          onClick = { request { features.revealPoll(postDescriptor) } }
        )
      }

      KurobaComposeTextBarButton(
        enabled = !isLoading,
        text = getString(R.string.gigglegrid_refresh),
        onClick = { load() }
      )

      if (canVote) {
        KurobaComposeTextBarButton(
          enabled = !isLoading && choices.isNotEmpty(),
          text = getString(R.string.gigglegrid_poll_vote),
          onClick = { vote() }
        )
      }
    }
  }

  @Composable
  private fun BuildNote(text: String, isError: Boolean = false) {
    val chanTheme = LocalChanTheme.current

    KurobaComposeText(
      modifier = Modifier.padding(4.dp),
      text = text,
      color = if (isError) chanTheme.errorColorCompose else chanTheme.textColorSecondaryCompose,
      fontSize = 12.ktu
    )
  }

  @Composable
  private fun BuildOption(poll: GigglegridPoll, option: GigglegridPoll.Option, canVote: Boolean) {
    val chanTheme = LocalChanTheme.current
    val isSelected = option.index in choices || option.index in poll.viewerChoices

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = 2.dp)
        .background(chanTheme.backColorSecondaryCompose)
        .kurobaClickable(
          enabled = canVote && !isLoading,
          bounded = true,
          onClick = {
            choices = when {
              !poll.multipleChoice -> setOf(option.index)
              option.index in choices -> choices - option.index
              else -> choices + option.index
            }
          }
        )
        .padding(8.dp)
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        KurobaComposeText(
          modifier = Modifier.weight(1f),
          text = GigglegridPostExtrasText.optionMark(isSelected, poll.multipleChoice) + option.label,
          color = if (isSelected) chanTheme.accentColorCompose else null
        )

        if (option.count != null) {
          KurobaComposeText(text = "${option.count} (${poll.percentOf(option)}%)", fontSize = 13.ktu)
        }
      }

      if (option.count != null) {
        Box(
          modifier = Modifier
            .padding(top = 4.dp)
            .fillMaxWidth(poll.percentOf(option) / 100f)
            .height(4.dp)
            .background(chanTheme.accentColorCompose)
        )
      }
    }
  }
}
