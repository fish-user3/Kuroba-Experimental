package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPlayer
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.lazylist.LazyColumnWithFastScroller
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor

/**
 * The shared playlist of a thread. The videos are opened on YouTube, watching them in sync with everybody else is only
 * possible on the page of the site.
 * */
class GigglegridPlayerController(
  context: Context,
  private val features: GigglegridFeatures,
  private val threadDescriptor: ChanDescriptor.ThreadDescriptor,
  private val openLink: (String) -> Unit,
  private val openSitePage: () -> Unit
) : GigglegridDialogController(context) {
  private var player by mutableStateOf<GigglegridPlayer?>(null)
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)
  private var newVideoUrl by mutableStateOf("")

  override val title: String = getString(R.string.gigglegrid_player)

  override fun onCreate() {
    super.onCreate()
    update()
  }

  private fun update(action: suspend () -> Unit = {}) {
    if (isLoading) {
      return
    }

    isLoading = true
    error = null

    launchCatching(onError = { throwable ->
      isLoading = false
      error = throwable.errorMessageOrClassName()
    }) {
      action()
      player = features.player(threadDescriptor)
      isLoading = false
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val chanTheme = LocalChanTheme.current
    val currentPlayer = player

    if (currentPlayer == null || currentPlayer.items.isEmpty()) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(120.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { update() }
      )
    } else {
      LazyColumnWithFastScroller(
        modifier = Modifier.fillMaxWidth().weight(weight = 1f, fill = false),
        state = rememberLazyListState(),
        draggableScrollbar = false
      ) {
        items(count = currentPlayer.items.size) { index -> BuildVideo(currentPlayer, currentPlayer.items[index]) }
      }

      error?.let { message -> KurobaComposeText(text = message, color = chanTheme.errorColorCompose, fontSize = 12.ktu) }
    }

    if (currentPlayer?.canEnqueue == true) {
      Row(verticalAlignment = Alignment.Bottom) {
        GigglegridTextField(
          modifier = Modifier.weight(1f),
          value = newVideoUrl,
          label = getString(R.string.gigglegrid_player_video_url),
          maxLength = 300,
          onValueChange = { newVideoUrl = it }
        )
        KurobaComposeTextBarButton(
          enabled = !isLoading && newVideoUrl.isNotBlank(),
          text = getString(R.string.add),
          onClick = {
            update {
              features.addToPlayer(threadDescriptor, newVideoUrl.trim())
              newVideoUrl = ""
            }
          }
        )
      }
    }

    Row(modifier = Modifier.align(Alignment.End)) {
      if (currentPlayer?.canVoteSkip == true && !currentPlayer.votedToSkip && currentPlayer.currentItemId != null) {
        KurobaComposeTextBarButton(
          enabled = !isLoading,
          text = getString(R.string.gigglegrid_player_skip, currentPlayer.skipVotes, currentPlayer.skipThreshold),
          onClick = { update { features.voteToSkip(threadDescriptor) } }
        )
      }

      KurobaComposeTextBarButton(
        text = getString(R.string.gigglegrid_open_site_page),
        onClick = {
          pop()
          openSitePage()
        }
      )
      KurobaComposeTextBarButton(enabled = !isLoading, text = getString(R.string.gigglegrid_refresh), onClick = { update() })
    }
  }

  @Composable
  private fun BuildVideo(player: GigglegridPlayer, item: GigglegridPlayer.Item) {
    val isCurrent = item.id == player.currentItemId

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .kurobaClickable(bounded = true, onClick = { openLink(item.url) })
        .padding(8.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      KurobaComposeText(
        modifier = Modifier.weight(1f),
        text = if (isCurrent) "\u25B6 ${item.title}" else item.title,
        color = if (isCurrent) LocalChanTheme.current.accentColorCompose else null,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )

      if (item.durationSec > 0) {
        KurobaComposeText(
          modifier = Modifier.padding(start = 8.dp),
          text = "%d:%02d".format(item.durationSec / 60, item.durationSec % 60),
          fontSize = 12.ktu
        )
      }

      if (item.canRemove) {
        KurobaComposeTextBarButton(
          enabled = !isLoading,
          text = getString(R.string.remove),
          onClick = { update { features.removeFromPlayer(threadDescriptor, item.id) } }
        )
      }
    }
  }
}
