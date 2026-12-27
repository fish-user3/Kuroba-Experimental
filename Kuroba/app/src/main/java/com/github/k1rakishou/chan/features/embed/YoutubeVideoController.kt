package com.github.k1rakishou.chan.features.embed

import android.content.Context
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.features.gigglegrid.player.YoutubePlayerView
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Plays one video inside of the app
 * */
class YoutubeVideoController(
  context: Context,
  private val video: LinkEmbed.Youtube,
  private val link: String,
  private val openLink: (String) -> Unit
) : GigglegridDialogController(context) {
  override val title: String = "YouTube"
  override val isFullScreen: Boolean = true

  private var playerView by mutableStateOf<YoutubePlayerView?>(null)

  override fun onCreate() {
    super.onCreate()

    launchCatching {
      if (!confirmProxyBypass("https://www.youtube.com/".toHttpUrl())) {
        pop()
        return@launchCatching
      }

      playerView = YoutubePlayerView(
        context = context,
        userAgent = appConstants.userAgentMightBeOverridden,
        onLinkClicked = { url -> openOutside(url) },
        onCrashed = { pop() },
        video = video
      )
    }
  }

  override fun onDestroy() {
    super.onDestroy()
    playerView?.release()
    playerView = null
  }

  private fun openOutside(url: String) {
    pop()
    openLink(url)
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    playerView?.let { view ->
      // It draws over the title otherwise
      AndroidView(modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(), factory = { view })
    }

    KurobaComposeTextBarButton(
      text = getString(R.string.link_embed_open_outside),
      onClick = { openOutside(link) }
    )
  }
}
