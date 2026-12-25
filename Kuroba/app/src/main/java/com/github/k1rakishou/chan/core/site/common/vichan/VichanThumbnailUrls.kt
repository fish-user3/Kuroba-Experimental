package com.github.k1rakishou.chan.core.site.common.vichan

import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * The api doesn't tell the extension of thumbnails, and it depends on the settings of the site. Tries all of them and
 * remembers what has worked.
 * */
class VichanThumbnailUrls {
  private val foundExtensions = ConcurrentHashMap<String, String>()

  fun candidates(url: HttpUrl): List<HttpUrl> {
    val extension = thumbnailExtension(url) ?: return listOf(url)

    return (listOfNotNull(foundExtensions[extension], extension) + EXTENSIONS)
      .distinct()
      .map { newExtension -> url.withExtension(newExtension) }
  }

  fun onFound(url: HttpUrl, actualUrl: HttpUrl) {
    val extension = thumbnailExtension(url) ?: return
    foundExtensions[extension] = thumbnailExtension(actualUrl) ?: return
  }

  private fun thumbnailExtension(url: HttpUrl): String? {
    val segments = url.pathSegments
    if (segments.size != 3 || segments[1] != "thumb") {
      return null
    }

    return segments[2].substringAfterLast('.', "").takeIf { extension -> extension in EXTENSIONS }
  }

  private fun HttpUrl.withExtension(extension: String): HttpUrl {
    val fileName = pathSegments[2].substringBeforeLast('.')
    return newBuilder().setPathSegment(2, "$fileName.$extension").build()
  }

  companion object {
    private val EXTENSIONS = listOf("jpg", "png", "webp", "gif", "jpeg")
  }
}
