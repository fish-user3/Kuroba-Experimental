package com.github.k1rakishou.chan.features.embed

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Links that are shown right in the post and are opened inside of the app
 * */
sealed interface LinkEmbed {
  val previewUrl: HttpUrl?
  val isPlayable: Boolean

  data class Youtube(val videoId: String, val startSec: Int) : LinkEmbed {
    override val previewUrl: HttpUrl
      get() = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg".toHttpUrl()
    override val isPlayable: Boolean = true
  }

  /**
   * @param previewUrl null for videos, there are no thumbnails and the whole file would have to be downloaded
   * */
  data class Catbox(override val previewUrl: HttpUrl?) : LinkEmbed {
    override val isPlayable: Boolean = previewUrl == null
  }

  companion object {
    private val YOUTUBE_HOSTS = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtube-nocookie.com")
    private val YOUTUBE_PATHS = setOf("shorts", "live", "embed", "v")
    private val YOUTUBE_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")
    private val YOUTUBE_TIME_REGEX = Regex("(?:(\\d{1,2})h)?(?:(\\d{1,4})m)?(?:(\\d{1,6})s?)?")
    private val CATBOX_HOSTS = setOf("files.catbox.moe", "litter.catbox.moe")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp")
    private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mov", "mkv")

    fun of(link: String): LinkEmbed? {
      val url = link.trim().toHttpUrlOrNull()
        ?: return null

      return youtube(url) ?: catbox(url)
    }

    private fun youtube(url: HttpUrl): Youtube? {
      val path = url.pathSegments
      val host = url.host.removePrefix("www.")
      val videoId = when {
        host == "youtu.be" -> path.first()
        host !in YOUTUBE_HOSTS -> null
        path.first() == "watch" -> url.queryParameter("v")
        path.first() in YOUTUBE_PATHS -> path.getOrNull(1)
        else -> null
      }

      return videoId
        ?.takeIf { id -> YOUTUBE_ID_REGEX.matches(id) }
        ?.let { id -> Youtube(id, seconds(url.queryParameter("t") ?: url.queryParameter("start"))) }
    }

    private fun seconds(time: String?): Int {
      val (hours, minutes, seconds) = YOUTUBE_TIME_REGEX.matchEntire(time.orEmpty())?.destructured
        ?: return 0

      return (hours.toIntOrNull() ?: 0) * 3600 + (minutes.toIntOrNull() ?: 0) * 60 + (seconds.toIntOrNull() ?: 0)
    }

    private fun catbox(url: HttpUrl): Catbox? {
      if (url.host !in CATBOX_HOSTS) {
        return null
      }

      return when (url.pathSegments.last().substringAfterLast('.', "").lowercase()) {
        in IMAGE_EXTENSIONS -> Catbox(previewUrl = url.newBuilder().scheme("https").build())
        in VIDEO_EXTENSIONS -> Catbox(previewUrl = null)
        else -> null
      }
    }
  }
}
