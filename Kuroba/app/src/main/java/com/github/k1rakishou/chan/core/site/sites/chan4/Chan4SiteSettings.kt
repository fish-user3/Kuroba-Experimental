package com.github.k1rakishou.chan.core.site.sites.chan4

import android.webkit.CookieManager
import com.github.k1rakishou.chan.core.site.SiteDependencies
import com.github.k1rakishou.chan.core.site.settings.SiteSpecificSettings
import com.github.k1rakishou.common.KurobaCookie
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.github.k1rakishou.v2.KurobaInitialSettingsState
import com.github.k1rakishou.v2.KurobaSettingInfo
import com.github.k1rakishou.v2.KurobaSettingKey
import com.github.k1rakishou.v2.settings.KurobaBooleanSetting
import com.github.k1rakishou.v2.settings.KurobaCookieSetting
import com.github.k1rakishou.v2.settings.KurobaEnumSetting
import com.github.k1rakishou.v2.settings.KurobaMoshiSetting
import com.github.k1rakishou.v2.settings.KurobaStringSetting
import okhttp3.Headers

class Chan4SiteSettings(
  private val siteDescriptor: SiteDescriptor,
  dependencies: SiteDependencies,
) : SiteSpecificSettings, KurobaSettingInfo {
  override val backupable: Boolean = true
  override val initialSettingsState: KurobaInitialSettingsState = dependencies.kurobaSettings.initialSettingsState

  val passToken by lazy {
    KurobaStringSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.PassToken(siteDescriptor.siteName),
      default = ""
    )
  }

  val passPin by lazy {
    KurobaStringSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.PassPin(siteDescriptor.siteName),
      default = ""
    )
  }

  val passId by lazy {
    KurobaStringSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.PassId(siteDescriptor.siteName),
      default = ""
    )
  }

  val lastUsedFlagPerBoard by lazy {
    KurobaStringSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.Flag(siteDescriptor.siteName),
      default = "0"
    )
  }

  // See storePostingCookieOfWebView()
  @Volatile
  private var lastWebViewCookie: String? = null

  // 4chan_pass cookie
  val postingCookie by lazy {
    KurobaCookieSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      moshi = dependencies.moshi,
      key = KurobaSettingKey.Site.Chan4.PostingCookie(siteDescriptor.siteName)
    )
  }

  val checkPostAcknowledged by lazy {
    KurobaBooleanSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.CheckPostAcknowledged(siteDescriptor.siteName),
      default = false
    )
  }

  // 4chan trusts its own page more than the app, see Chan4PagePostFlow
  val postOnSitePage by lazy {
    KurobaBooleanSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.PostOnSitePage(siteDescriptor.siteName),
      default = false
    )
  }

  val captchaType by lazy {
    KurobaEnumSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      clazz = Chan4.CaptchaType::class.java,
      key = KurobaSettingKey.Site.Chan4.CaptchaType(siteDescriptor.siteName),
      default = Chan4.CaptchaType.CHAN4_CAPTCHA
    )
  }

  val captchaSettings by lazy {
    KurobaMoshiSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      moshi = dependencies.moshi,
      clazz = Chan4CaptchaSettings::class.java,
      key = KurobaSettingKey.Site.Chan4.CaptchaSettings(siteDescriptor.siteName),
      default = Chan4CaptchaSettings()
    )
  }

  // Whether the email verification was completed. The verified 4chan_pass cookie itself is stored in postingCookie.
  val emailVerified by lazy {
    KurobaBooleanSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.EmailVerified(siteDescriptor.siteName),
      default = false
    )
  }

  // Raw WebView cookies ("key1=value1; key2=value2") captured after requesting the email verification link (step 1).
  // They are restored into the WebView when opening the verification link (step 2) because 4chan checks that both
  // steps were done by the same browser.
  val emailVerificationRequestCookies by lazy {
    KurobaStringSetting(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      key = KurobaSettingKey.Site.Chan4.EmailVerificationRequestCookies(siteDescriptor.siteName),
      default = ""
    )
  }

  /**
   * 4chan recognizes a poster by the 4chan_pass cookie and trusts a new one the least (more captchas, "Posting from
   * your IP range has been blocked"). It may send the cookie with any response of sys.4chan.org so it must be kept from
   * all of them, like a browser does. Otherwise every request looks like it was made by somebody new.
   * */
  suspend fun storePostingCookie(headers: Headers) {
    if (!captchaSettings.read().rememberCaptchaCookies) {
      Logger.d(TAG, "storePostingCookie() rememberCaptchaCookies is false")
      return
    }

    val newCookie = parsePostingCookie(headers.values(SET_COOKIE_HEADER))
    if (newCookie == null) {
      Logger.debug(TAG) { "storePostingCookie() no usable '${Chan4.POSTING_COOKIE}' cookie in the response" }
      return
    }

    Logger.debug(TAG) { "storePostingCookie() storing a new '${Chan4.POSTING_COOKIE}' cookie" }
    postingCookie.write(newCookie)
    sendPostingCookieToWebView()
  }

  /**
   * The captcha is loaded by the app but the post is sent by the page, for 4chan it must be the same poster
   * */
  suspend fun sendPostingCookieToWebView() {
    val value = postingCookie.read()?.value
    if (value == null || !postOnSitePage.read() || !isPostingCookieValid(value) || value == readWebViewCookie()?.value) {
      return
    }

    lastWebViewCookie = value
    withWebViewCookies { cookieManager ->
      cookieManager.setCookie(
        SYS_URL,
        "${Chan4.POSTING_COOKIE}=$value; Domain=.4chan.org; Path=/; Max-Age=$WEB_VIEW_COOKIE_LIFETIME_SEC; Secure; HttpOnly"
      )
    }
  }

  /**
   * 4chan has already accepted posts with the cookie of the page, so that one is preferred
   * */
  suspend fun storePostingCookieOfWebView() {
    if (!postOnSitePage.read() || !captchaSettings.read().rememberCaptchaCookies) {
      return
    }

    val webViewCookie = readWebViewCookie()
      ?: return
    // The one of the app was changed since then if it's a different one
    if (webViewCookie.value == lastWebViewCookie) {
      return
    }

    lastWebViewCookie = webViewCookie.value
    if (webViewCookie.value != postingCookie.read()?.value) {
      postingCookie.write(webViewCookie)
    }
  }

  fun clearPostingCookieOfWebView() {
    withWebViewCookies { cookieManager ->
      cookieManager.setCookie(SYS_URL, "${Chan4.POSTING_COOKIE}=; Domain=.4chan.org; Path=/; Max-Age=0; Secure")
      cookieManager.setCookie(SYS_URL, "${Chan4.POSTING_COOKIE}=; Path=/; Max-Age=0; Secure")
    }
  }

  private fun readWebViewCookie(): KurobaCookie? {
    return withWebViewCookies { cookieManager -> cookieManager.getCookie(SYS_URL) }
      ?.let { cookies -> KurobaCookie.fromRawCookie(cookies, Chan4.POSTING_COOKIE) }
      ?.takeIf { cookie -> isPostingCookieValid(cookie.value) && cookie.value != DELETED_COOKIE_VALUE }
  }

  private fun <T> withWebViewCookies(func: (CookieManager) -> T): T? {
    return try {
      func(CookieManager.getInstance())
    } catch (error: RuntimeException) {
      // WebView is not installed or is being updated
      Logger.e(TAG, "withWebViewCookies() error", error)
      null
    }
  }

  companion object {
    private const val TAG = "Chan4SiteSettings"
    private const val SET_COOKIE_HEADER = "Set-Cookie"
    private const val SYS_URL = "https://sys.4chan.org/"
    private const val WEB_VIEW_COOKIE_LIFETIME_SEC = 180 * 24 * 60 * 60
    private const val DELETED_COOKIE_VALUE = "deleted"

    private val COOKIE_VALUE_REGEX = Regex("[\\x21-\\x3A\\x3C-\\x7E]{1,4096}")

    // okhttp refuses to send bad headers, such a cookie would break every following request
    internal fun isPostingCookieValid(value: String): Boolean = COOKIE_VALUE_REGEX.matches(value)

    // The last one wins, like in a browser
    internal fun parsePostingCookie(setCookieHeaders: List<String>): KurobaCookie? {
      return setCookieHeaders
        .lastOrNull { header -> header.trimStart().startsWith("${Chan4.POSTING_COOKIE}=") }
        ?.let { header -> KurobaCookie.fromRawCookie(header, Chan4.POSTING_COOKIE) }
        ?.takeIf { cookie -> isPostingCookieValid(cookie.value) && cookie.value != DELETED_COOKIE_VALUE }
        ?.takeUnless { cookie -> cookie.expired(System.currentTimeMillis()) }
    }
  }
}
