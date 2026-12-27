package com.github.k1rakishou.chan.features.gigglegrid.player

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPlayer
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient.Companion.string
import com.github.k1rakishou.chan.features.embed.LinkEmbed
import com.google.gson.JsonParser
import java.util.Locale
import kotlin.math.abs

/**
 * The page with the player of YouTube and the scripts that control it. Nothing of the site gets into the page except for
 * ids of videos (they can only have letters, digits, "-" and "_") and numbers.
 * */
internal object YoutubeEmbed {
  const val SCRIPT_THAT_READS_STATE = "typeof playerState === 'function' ? playerState() : null"
  private const val MAX_DRIFT_SEC = 1.5

  /**
   * @param video is played right away with the controls of YouTube, otherwise the player is controlled by the app
   * */
  fun page(nonce: String, video: LinkEmbed.Youtube? = null): String {
    val playerVars = if (video == null) {
      "controls: 0, disablekb: 1, fs: 0"
    } else {
      "controls: 1, fs: 0, autoplay: 1, start: ${video.startSec}"
    }
    val videoId = video?.let { "videoId: '${it.videoId}'," }.orEmpty()

    return """
      <!DOCTYPE html>
      <html>
      <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1">
      <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-$nonce';
        script-src 'nonce-$nonce' https://www.youtube.com;
        frame-src https://www.youtube-nocookie.com https://www.youtube.com">
      <meta name="referrer" content="strict-origin-when-cross-origin">
      <style nonce="$nonce">
      html, body { margin: 0; height: 100%; background: #000; overflow: hidden; }
      iframe, #player { width: 100%; height: 100%; border: 0; display: block; }
      </style>
      </head>
      <body>
      <div id="player"></div>
      <script nonce="$nonce">
      var player = null, ready = false, videoId = null, errorCode = null;
      function onYouTubeIframeAPIReady() {
        player = new YT.Player('player', {
          host: 'https://www.youtube-nocookie.com',
          $videoId
          width: '100%',
          height: '100%',
          playerVars: { playsinline: 1, rel: 0, $playerVars, origin: location.origin },
          events: {
            onReady: function () { ready = true; },
            onError: function (event) { errorCode = event.data; }
          }
        });
      }
      function load(id, position, play) {
        if (!ready) { return; }
        videoId = id;
        errorCode = null;
        player[play ? 'loadVideoById' : 'cueVideoById']({ videoId: id, startSeconds: position });
      }
      function command(name, argument) {
        if (ready) { player[name](argument, true); }
      }
      function playerState() {
        if (!ready) { return null; }
        return JSON.stringify({
          video: videoId, error: errorCode, state: player.getPlayerState(),
          position: player.getCurrentTime(), duration: player.getDuration()
        });
      }
      </script>
      <script nonce="$nonce" src="https://www.youtube.com/iframe_api"></script>
      </body>
      </html>
    """.trimIndent()
  }

  data class State(
    val videoId: String?,
    val errorCode: Int?,
    val playerState: Int?,
    val positionSec: Double,
    val durationSec: Double
  ) {
    val isPlaying: Boolean
      get() = playerState == PLAYING || playerState == BUFFERING
    val hasEnded: Boolean
      get() = playerState == ENDED && durationSec > 0 && positionSec >= durationSec - 2

    companion object {
      private const val ENDED = 0
      private const val PLAYING = 1
      private const val BUFFERING = 3

      /**
       * @param result what WebView returns: a string with json inside of another json string
       * */
      fun parse(result: String?): State? {
        val text = try {
          JsonParser.parseString(result.orEmpty()).takeIf { element -> element.isJsonPrimitive }?.asString
        } catch (ignored: RuntimeException) {
          null
        }

        val json = text?.let { GigglegridPostingClient.parseJsonObject(it) }
          ?: return null

        fun seconds(name: String): Double = json.string(name)?.toDoubleOrNull()?.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0

        return State(
          videoId = json.string("video"),
          errorCode = json.string("error")?.toIntOrNull(),
          playerState = json.string("state")?.toIntOrNull(),
          positionSec = seconds("position"),
          durationSec = seconds("duration")
        )
      }
    }
  }

  /**
   * @return the script that brings the player to where everybody else is, null if it's already there
   * */
  fun syncScript(player: GigglegridPlayer, state: State, serverNow: Long): String? {
    val item = player.currentItem
    if (item == null) {
      return if (state.isPlaying) "command('pauseVideo')" else null
    }

    val position = player.positionSecAt(serverNow)
    val formattedPosition = String.format(Locale.US, "%.2f", position)

    if (state.videoId != item.youtubeId) {
      return "load('${item.youtubeId}', $formattedPosition, ${player.isPlaying})"
    }

    // Playing it again would start it from the beginning
    if (state.errorCode != null || state.hasEnded && position >= state.durationSec - 2) {
      return null
    }

    val commands = buildList {
      if (abs(state.positionSec - position) > MAX_DRIFT_SEC) {
        add("command('seekTo', $formattedPosition)")
      }
      if (state.isPlaying != player.isPlaying) {
        add(if (player.isPlaying) "command('playVideo')" else "command('pauseVideo')")
      }
    }

    return commands.joinToString(separator = ";").ifEmpty { null }
  }
}
