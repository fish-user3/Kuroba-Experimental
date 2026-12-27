package com.github.k1rakishou.chan.features.gigglegrid.player

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityListener
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPlayer
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridThreadEvent
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridChip
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogButtons
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridListStatus
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridTextField
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.lazylist.LazyColumnWithFastScroller
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException

/**
 * The shared playlist of a thread. The current video is played at the same position as for everybody else.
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

  private val clock = PlayerClock { SystemClock.elapsedRealtime() }
  private var playerView by mutableStateOf<YoutubePlayerView?>(null)
  private var videoError by mutableStateOf(false)
  private var endedItemId: String? = null

  // Nobody watches it in the background
  private val visibilityListener = ApplicationVisibilityListener { visibility ->
    if (visibility.isInBackground()) {
      stopWatching()
    }
  }

  override fun onCreate() {
    super.onCreate()
    applicationVisibilityManager.addListener(visibilityListener)
    update()

    controllerScope.launch {
      features.threadEvents.collect { (eventThread, event) ->
        if (eventThread == threadDescriptor && event is GigglegridThreadEvent.PlayerUpdated) {
          player = player?.updatedBy(event.player)
        }
      }
    }

    controllerScope.launch {
      while (true) {
        delay(REFRESH_INTERVAL_MS)
        if (features.listenedThread.value != threadDescriptor && applicationVisibilityManager.isAppInForeground()) {
          refreshSilently()
        }
      }
    }

    controllerScope.launch {
      while (true) {
        delay(SYNC_INTERVAL_MS)
        sync()
      }
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    applicationVisibilityManager.removeListener(visibilityListener)
    stopWatching()
  }

  private suspend fun loadPlayer() {
    val requestedAt = SystemClock.elapsedRealtime()
    val newPlayer = features.player(threadDescriptor)
    newPlayer.serverNow?.let { serverNow -> clock.onServerTime(serverNow, requestedAt, SystemClock.elapsedRealtime()) }
    player = newPlayer
  }

  private suspend fun refreshSilently() {
    try {
      loadPlayer()
    } catch (error: IOException) {
      Logger.error(TAG) { "Failed to refresh the player: ${error.message}" }
    }
  }

  private suspend fun sync() {
    val view = playerView ?: return
    val state = view.readState() ?: return
    val currentPlayer = player ?: return
    if (view !== playerView) {
      return
    }

    videoError = state.errorCode != null
    YoutubeEmbed.syncScript(currentPlayer, state, clock.now())?.let { script -> view.runScript(script) }

    val item = currentPlayer.currentItem
    if (item == null || item.id == endedItemId || state.videoId != item.youtubeId || !state.hasEnded) {
      return
    }

    // Only when it has ended for the others as well
    if (currentPlayer.isPlaying && currentPlayer.positionSecAt(clock.now()) >= state.durationSec - 2) {
      endedItemId = item.id
      try {
        player = currentPlayer.updatedBy(features.advancePlayer(threadDescriptor, item.id))
      } catch (error: IOException) {
        Logger.error(TAG) { "Failed to switch to the next video: ${error.message}" }
      }
    }
  }

  private fun watch() {
    launchCatching {
      if (playerView != null || !confirmProxyBypass(YOUTUBE_URL)) {
        return@launchCatching
      }

      playerView = YoutubePlayerView(
        context = context,
        userAgent = appConstants.userAgentMightBeOverridden,
        onLinkClicked = { link -> openLink(link) },
        onCrashed = { stopWatching() }
      )
    }
  }

  private fun stopWatching() {
    playerView?.release()
    playerView = null
    videoError = false
  }

  private fun control(control: GigglegridPlayer.Control) = update { features.controlPlayer(threadDescriptor, control) }

  private fun seekBy(seconds: Int) {
    val currentPlayer = player ?: return
    control(GigglegridPlayer.Control.Seek((currentPlayer.positionSecAt(clock.now()) + seconds).coerceAtLeast(0.0)))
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
      loadPlayer()
      isLoading = false
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val chanTheme = LocalChanTheme.current
    val currentPlayer = player

    playerView?.let { view ->
      key(view) {
        AndroidView(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clipToBounds(), factory = { view })
      }

      if (videoError) {
        KurobaComposeText(
          text = getString(R.string.gigglegrid_player_video_error),
          color = chanTheme.errorColorCompose,
          fontSize = 12.ktu
        )
      }
    }

    if (currentPlayer?.canControl == true) {
      BuildControls(currentPlayer)
    }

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

    GigglegridDialogButtons {
      if (playerView != null) {
        KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_stop), onClick = { stopWatching() })
      } else if (currentPlayer?.currentItem != null) {
        KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_player_watch), onClick = { watch() })
      }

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
  private fun BuildControls(player: GigglegridPlayer) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      GigglegridChip(text = "\u23EE", enabled = !isLoading, onClick = { control(GigglegridPlayer.Control.Previous) })
      GigglegridChip(text = "-10", enabled = !isLoading, onClick = { seekBy(-SEEK_SEC) })
      GigglegridChip(
        text = getString(if (player.isPlaying) R.string.gigglegrid_player_pause else R.string.gigglegrid_voice_play),
        enabled = !isLoading,
        onClick = { control(if (player.isPlaying) GigglegridPlayer.Control.Pause else GigglegridPlayer.Control.Play) }
      )
      GigglegridChip(text = "+10", enabled = !isLoading, onClick = { seekBy(SEEK_SEC) })
      GigglegridChip(text = "\u23ED", enabled = !isLoading, onClick = { control(GigglegridPlayer.Control.Next) })
      GigglegridChip(
        text = getString(R.string.gigglegrid_player_loop),
        selected = player.loopPlaylist,
        enabled = !isLoading,
        onClick = { control(GigglegridPlayer.Control.Loop(!player.loopPlaylist)) }
      )
      GigglegridChip(
        text = getString(R.string.clear),
        enabled = !isLoading,
        onClick = { control(GigglegridPlayer.Control.Clear) }
      )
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

      if (player.canControl && !isCurrent) {
        KurobaComposeTextBarButton(
          enabled = !isLoading,
          text = getString(R.string.gigglegrid_voice_play),
          onClick = { control(GigglegridPlayer.Control.Select(item.id)) }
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

  companion object {
    private const val TAG = "GigglegridPlayerController"
    private const val SYNC_INTERVAL_MS = 1_000L
    private const val REFRESH_INTERVAL_MS = 12_000L
    private const val SEEK_SEC = 10
    private val YOUTUBE_URL = "https://www.youtube.com/".toHttpUrl()
  }
}
