package com.github.k1rakishou.chan.ui.captcha.flow

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.github.k1rakishou.chan.BuildConfig
import com.github.k1rakishou.core_logger.Logger
import java.util.Locale

/**
 * What has happened on the page of a site, so that problems with posting can be found. It must never contain the post,
 * cookies, captchas or parameters of urls.
 * */
internal class SitePageReport(
  private val currentTime: () -> Long = SystemClock::elapsedRealtime,
  private val log: (String) -> Unit = { line -> Logger.d(TAG, line) }
) {
  private val startTime = currentTime()
  private val events = ArrayDeque<String>()

  @Synchronized
  fun add(event: String) {
    val time = (currentTime() - startTime) / 1000f
    val line = "%.1f s: %s".format(Locale.ENGLISH, time, event.take(MAX_EVENT_LENGTH))
    log(line)

    events.addLast(line)
    if (events.size > MAX_EVENTS) {
      // How it has started is the most important part
      events.removeAt(FIRST_EVENTS)
    }
  }

  @Synchronized
  fun create(webViewVersion: String?, pageState: String?): String {
    return buildString {
      appendLine("KurobaEx ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.SDK_INT}, WebView $webViewVersion")
      events.forEach { event -> appendLine(event) }
      append("Page: ${pageState?.take(MAX_STATE_LENGTH)}")
    }
  }

  companion object {
    private const val TAG = "SitePageReport"
    private const val MAX_EVENTS = 150
    private const val FIRST_EVENTS = 50
    private const val MAX_EVENT_LENGTH = 300
    private const val MAX_STATE_LENGTH = 3000
    private val NUMBERS_REGEX = Regex("\\d{4,}")
    private val PRIVATE_REGEX = Regex(
      "[A-Za-z0-9+/=_-]{24,}|\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b|" +
        "\\b(?:[0-9a-fA-F]{1,4}:){4,7}[0-9a-fA-F]{0,4}"
    )
    private val SPACES_REGEX = Regex("\\s*\\n\\s*")
    private val URL_REGEX = Regex("https?://[^\\s'\"()]+")

    /**
     * Without the parameters and the number of the thread
     * */
    fun shortUrl(url: String): String {
      val withoutParameters = url.substringBefore('?').substringBefore('#').substringAfter("://")
      return withoutParameters.replace(NUMBERS_REGEX, "N").take(100)
    }

    fun shortUrl(url: Uri): String = shortUrl(url.toString())

    /**
     * Without everything that may belong to the user (tokens, IPs)
     * */
    fun cleanHtml(html: String): String {
      return PRIVATE_REGEX.replace(html, "(removed)").replace(SPACES_REGEX, "\n")
    }

    fun cleanMessage(message: String): String {
      return URL_REGEX.replace(message) { match -> shortUrl(match.value) }.take(200)
    }
  }
}
