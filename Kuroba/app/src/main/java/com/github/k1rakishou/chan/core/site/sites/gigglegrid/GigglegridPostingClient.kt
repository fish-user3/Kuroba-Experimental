package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.base.okhttp.interceptor.CloudFlareInterceptor
import com.github.k1rakishou.chan.core.site.http.addOriginHeader
import com.github.k1rakishou.chan.core.site.http.limitedBodyString
import com.github.k1rakishou.chan.core.site.http.withoutRedirects
import com.github.k1rakishou.chan.ui.captcha.flow.CaptchaWidget
import com.github.k1rakishou.common.CookieBuilder
import com.github.k1rakishou.common.addOrReplaceCookieHeader
import com.github.k1rakishou.common.isNotNullNorBlank
import com.github.k1rakishou.common.suspendCall
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Everything that has to be done before a post can be sent: the "block bypass" pass (captcha + proof-of-work, good for
 * multiple posts, stored in a cookie) and the post token.
 * */
class GigglegridPostingClient(
  private val baseUrl: HttpUrl,
  private val cookieStorage: CookieStorage,
  private val okHttpClient: () -> OkHttpClient,
  private val modifyRequest: (Request.Builder) -> Unit
) {

  /**
   * What the site has refused to do without a pass the last time (besides posting), the next pass is requested for it.
   * */
  @Volatile
  private var refusedScope: String? = null

  private val cookiesMutex = Mutex()

  @Volatile
  private var exemptionRefused = false

  suspend fun isPassRequired(isNewThread: Boolean): Boolean {
    val postingScope = if (isNewThread) "post_thread" else "post_reply"
    return isPassRequired(postingScope) || refusedScope?.let { scope -> isPassRequired(scope) } == true
  }

  /**
   * @return true if a pass has to be requested before doing what the [scope] is for
   * */
  suspend fun isPassRequiredFor(scope: String): Boolean {
    return isPassRequired(scope).also { required -> if (required) refusedScope = scope }
  }

  fun forgetScopes(scopes: List<String>) {
    if (refusedScope in scopes) {
      refusedScope = null
    }
  }

  /**
   * The site wants a pass even though it should not.
   * */
  fun onPassRefused() {
    exemptionRefused = true
  }

  private suspend fun isPassRequired(scope: String): Boolean {
    val url = apiUrl("block-bypass")
      .newBuilder()
      .addQueryParameter("scope", scope)
      .build()

    val status = request(url)
    return status.boolean("enabled")
      && status.boolean("required")
      && !status.boolean("valid")
      && !isExempt(scope)
  }

  // The page of the site doesn't ask registered users for a pass either
  private suspend fun isExempt(scope: String): Boolean {
    // Nobody can be logged in without cookies
    if (exemptionRefused || cookieStorage.load(baseUrl.host).isNullOrEmpty()) {
      return false
    }

    val setting = if (scope in ACCOUNT_SCOPES) "exempt_registered_auth" else "exempt_registered"
    if (!request(apiUrl("site-config")).obj("block_bypass").boolean(setting)) {
      return false
    }

    return request(apiUrl("auth", "me")).obj("account").string("kind") == "registered"
  }

  /**
   * @return null if there is no captcha
   * */
  suspend fun captchaWidget(): CaptchaWidget? {
    val blockBypass = request(apiUrl("site-config")).get("block_bypass")
      ?.takeIf { element -> element.isJsonObject }
      ?.asJsonObject
      ?: throw IOException("The site didn't send captcha info")

    val provider = when (val name = blockBypass.string("captcha_provider")) {
      "none" -> return null
      "hcaptcha" -> CaptchaWidget.Provider.HCaptcha
      "turnstile" -> CaptchaWidget.Provider.Turnstile
      else -> throw IOException("The site uses an unknown captcha: '${name?.take(32)}'")
    }

    return CaptchaWidget(provider, blockBypass.string("captcha_site_key") ?: "")
  }

  suspend fun startChallenge(captchaToken: String?): Challenge {
    val body = JsonObject()
    if (captchaToken != null) {
      body.addProperty("captcha_token", captchaToken)
    }

    val response = request(apiUrl("block-bypass", "captcha"), body)
    val pow = response.get("pow")
      ?.takeIf { element -> element.isJsonObject }
      ?.asJsonObject

    return Challenge(
      challenge = response.string("challenge") ?: throw IOException("No challenge in the response"),
      seed = response.string("seed") ?: throw IOException("No seed in the response"),
      powParams = GigglegridPow.Params(
        memoryKib = pow.int("memory_kib"),
        iterations = pow.int("iterations"),
        subProofs = pow.int("sub_proofs"),
        bits = pow.int("bits")
      )
    )
  }

  suspend fun finishChallenge(challenge: Challenge, solutions: List<String>) {
    val body = JsonObject()
    body.addProperty("challenge", challenge.challenge)
    body.add("solutions", JsonArray().also { array -> solutions.forEach { solution -> array.add(solution) } })

    if (!request(apiUrl("block-bypass"), body).boolean("valid")) {
      throw IOException("The site didn't accept the verification")
    }
  }

  suspend fun postToken(): String {
    return request(apiUrl("post-token")).string("token")
      ?: throw IOException("No post token in the response")
  }

  /**
   * @param scope is what the pass is needed for in case the site asks for one
   * @throws ApiException when the site has refused the request
   * */
  suspend fun api(
    method: String,
    path: List<String>,
    query: Map<String, String> = emptyMap(),
    body: JsonObject? = null,
    scope: String? = null,
    maxResponseSize: Long = MAX_API_RESPONSE_SIZE,
    withCookies: Boolean = true
  ): JsonObject {
    val url = apiUrl(path).newBuilder()
      .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
      .build()

    try {
      return request(url, body, method, maxResponseSize, withCookies)
        .also { if (scope != null && refusedScope == scope) refusedScope = null }
    } catch (error: ApiException) {
      if (error.isPassRequired) {
        onPassRefused()
        if (scope != null) {
          refusedScope = scope
        }
      }

      throw error
    }
  }

  /**
   * Server-sent events. Ends when the connection is lost.
   * */
  fun eventStream(path: List<String>, withCookies: Boolean = false): Flow<ServerEvent> = callbackFlow {
    val requestBuilder = Request.Builder()
      .url(apiUrl(path))
      .header("Accept", EVENT_STREAM_TYPE)
      // A compressed stream may be delayed
      .header("Accept-Encoding", "identity")
    modifyRequest(requestBuilder)
    if (withCookies) {
      addCookies(requestBuilder)
    }

    val client = okHttpClient().withoutRedirects().newBuilder()
      .callTimeout(0, TimeUnit.SECONDS)
      // The site sends something at least every half a minute
      .readTimeout(EVENT_STREAM_TIMEOUT_SEC, TimeUnit.SECONDS)
      .build()
    val call = client.newCall(requestBuilder.build())

    call.enqueue(object : Callback {
      override fun onFailure(call: Call, e: IOException) {
        close(e)
      }

      override fun onResponse(call: Call, response: Response) {
        val error = try {
          response.use {
            if (!response.isSuccessful || response.header("Content-Type")?.startsWith(EVENT_STREAM_TYPE) != true) {
              throw EventStreamRefusedException(response.code)
            }

            readEvents(response.body.source()) { event -> trySendBlocking(event) }
          }
          null
        } catch (error: IOException) {
          error
        }

        close(error)
      }
    })

    awaitClose { call.cancel() }
  }.buffer(EVENT_STREAM_BUFFER_SIZE)

  suspend fun openWebSocket(url: HttpUrl, listener: WebSocketListener): WebSocket {
    require(url.host == baseUrl.host && url.port == baseUrl.port) { "Not the site: ${url.host}" }

    val requestBuilder = Request.Builder()
      .url(url)
      .addOriginHeader(baseUrl)
    modifyRequest(requestBuilder)
    addCookies(requestBuilder)

    val client = okHttpClient().withoutRedirects().newBuilder()
      .pingInterval(WEB_SOCKET_PING_INTERVAL_SEC, TimeUnit.SECONDS)
      // There is no limit for the size of an uncompressed message in okhttp
      .addInterceptor { chain ->
        val request = chain.request().newBuilder().removeHeader(WEB_SOCKET_EXTENSIONS_HEADER).build()
        chain.proceed(request).newBuilder().removeHeader(WEB_SOCKET_EXTENSIONS_HEADER).build()
      }
      .build()
    return client.newWebSocket(requestBuilder.build(), listener)
  }

  suspend fun addCookies(requestBuilder: Request.Builder) {
    val cookies = cookieStorage.load(baseUrl.host)
    if (cookies.isNotNullNorBlank()) {
      requestBuilder.addOrReplaceCookieHeader(cookies)
    }
  }

  suspend fun storeCookies(response: Response) {
    if (response.request.url.host != baseUrl.host) {
      return
    }

    val setCookieHeaders = response.headers("Set-Cookie")
    if (setCookieHeaders.isEmpty()) {
      return
    }

    // Two responses at the same time must not remove the cookies of each other
    cookiesMutex.withLock { mergeCookies(setCookieHeaders) }
  }

  private suspend fun mergeCookies(setCookieHeaders: List<String>) {
    val oldCookies = cookieStorage.load(baseUrl.host)
    val cookieBuilder = CookieBuilder(oldCookies)

    setCookieHeaders.forEach { header ->
      val name = header.substringBefore('=').trim()
      val value = header.substringBefore(';').substringAfter('=', "").trim()

      // Those are handled by CloudFlareInterceptor
      if (name.startsWith("cf_") || name.startsWith("__cf")) {
        return@forEach
      }

      // okhttp refuses to send bad headers, storing such a cookie would break every following request
      if (!COOKIE_NAME_REGEX.matches(name) || !COOKIE_VALUE_REGEX.matches(value)) {
        return@forEach
      }

      if (value.isEmpty() || EXPIRED_COOKIE_REGEX.containsMatchIn(header)) {
        val namesToKeep = cookieBuilder.cookieParts().map { cookie -> cookie.key }.filter { key -> key != name }
        cookieBuilder.retainAllIn(namesToKeep)
      } else {
        cookieBuilder.addOrReplace(name, value)
      }
    }

    val newCookies = cookieBuilder.build()
    if (newCookies != oldCookies && newCookies.length <= MAX_COOKIES_LENGTH) {
      cookieStorage.save(baseUrl.host, newCookies)
    }
  }

  private fun apiUrl(vararg segments: String): HttpUrl = apiUrl(segments.asList())

  private fun apiUrl(segments: List<String>): HttpUrl {
    val builder = baseUrl.newBuilder().addPathSegments("api/v1")
    segments.forEach { segment -> builder.addPathSegment(segment) }
    return builder.build()
  }

  private suspend fun request(
    url: HttpUrl,
    body: JsonObject? = null,
    method: String = if (body == null) "GET" else "POST",
    maxResponseSize: Long = MAX_API_RESPONSE_SIZE,
    withCookies: Boolean = true
  ): JsonObject {
    return withContext(Dispatchers.IO) {
      val requestBuilder = Request.Builder().url(url)
      if (method != "GET") {
        val requestBody = body?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
          ?: "".toRequestBody(null).takeIf { method == "POST" }

        requestBuilder
          .method(method, requestBody)
          .addOriginHeader(baseUrl)
          .tag(
            CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors::class.java,
            CloudFlareInterceptor.IgnoreCloudFlareBotDetectionErrors
          )
      }

      modifyRequest(requestBuilder)
      if (withCookies) {
        addCookies(requestBuilder)
      }

      // The cookies must not end up on some other host
      val client = okHttpClient().withoutRedirects()

      client.suspendCall(requestBuilder.build()).use { response ->
        if (withCookies) {
          storeCookies(response)
        }

        val json = parseJsonObject(response.limitedBodyString(maxResponseSize))
        if (!response.isSuccessful || json == null) {
          val error = json?.let { ApiError.fromJson(it) }
          throw ApiException(
            code = error?.code,
            message = error?.message ?: "Bad response from the site (${response.code})"
          )
        }

        return@use json
      }
    }
  }

  interface CookieStorage {
    suspend fun load(host: String): String?
    suspend fun save(host: String, cookies: String)
  }

  class ServerEvent(val name: String, val data: String)

  class EventStreamRefusedException(val code: Int) : IOException("Bad response from the site ($code)")

  class Challenge(val challenge: String, val seed: String, val powParams: GigglegridPow.Params)

  class ApiException(val code: String?, message: String) : IOException(message) {
    val isPassRequired: Boolean
      get() = code == "BLOCK_BYPASS_REQUIRED"
  }

  data class ApiError(val code: String?, val message: String?) {
    companion object {
      fun fromJson(json: JsonObject): ApiError? {
        val error = json.get("error")
          ?.takeIf { element -> element.isJsonObject }
          ?.asJsonObject
          ?: return null

        return ApiError(error.string("code"), error.string("message")?.singleLine(MAX_ERROR_LENGTH))
      }
    }
  }

  companion object {
    private val ACCOUNT_SCOPES = setOf("login", "register")
    private const val EVENT_STREAM_TYPE = "text/event-stream"
    private const val EVENT_STREAM_TIMEOUT_SEC = 90L
    private const val EVENT_STREAM_BUFFER_SIZE = 8
    private const val WEB_SOCKET_PING_INTERVAL_SEC = 20L
    private const val WEB_SOCKET_EXTENSIONS_HEADER = "Sec-WebSocket-Extensions"
    private const val MAX_EVENT_LENGTH = 1024L * 1024
    private const val MAX_COOKIES_LENGTH = 8192
    private const val MAX_API_RESPONSE_SIZE = 4L * 1024 * 1024
    private const val MAX_ERROR_LENGTH = 500
    private val COOKIE_NAME_REGEX = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,256}")
    private val COOKIE_VALUE_REGEX = Regex("[\\x21-\\x3A\\x3C-\\x7E]{0,4096}")
    private val EXPIRED_COOKIE_REGEX = Regex(";\\s*max-age=(0|-\\d+)\\s*(;|$)", RegexOption.IGNORE_CASE)
    val JSON_MEDIA_TYPE = "application/json".toMediaType()

    internal fun readEvents(source: BufferedSource, onEvent: (ServerEvent) -> Unit) {
      var name = ""
      val data = StringBuilder()

      while (!source.exhausted()) {
        // Throws when the line is too long
        val line = source.readUtf8LineStrict(MAX_EVENT_LENGTH)
        val value = line.substringAfter(':', "").removePrefix(" ")

        when (line.substringBefore(':')) {
          "event" -> name = value
          "data" -> {
            if (data.length + value.length > MAX_EVENT_LENGTH) {
              throw IOException("The event is too big")
            }
            if (data.isNotEmpty()) {
              data.append('\n')
            }
            data.append(value)
          }
          // Comments and heartbeats start with a colon
          "" -> if (line.isEmpty()) {
            if (data.isNotEmpty()) {
              onEvent(ServerEvent(name, data.toString()))
            }
            name = ""
            data.setLength(0)
          }
        }
      }
    }

    fun parseJsonObject(json: String): JsonObject? {
      return try {
        JsonParser.parseString(json).takeIf { element -> element.isJsonObject }?.asJsonObject
      } catch (ignored: Throwable) {
        null
      }
    }

    private fun JsonObject?.primitive(name: String): JsonElement? {
      return this?.get(name)?.takeIf { element -> element.isJsonPrimitive }
    }

    fun JsonObject?.obj(name: String): JsonObject? {
      return this?.get(name)?.takeIf { element -> element.isJsonObject }?.asJsonObject
    }

    fun JsonObject?.array(name: String): List<JsonObject> {
      return this?.get(name)?.takeIf { element -> element.isJsonArray }?.asJsonArray
        ?.mapNotNull { element -> element.takeIf { it.isJsonObject }?.asJsonObject }
        ?: emptyList()
    }

    fun JsonObject?.string(name: String): String? = primitive(name)?.asString
    fun JsonObject?.boolean(name: String): Boolean = primitive(name)?.asBoolean ?: false
    fun JsonObject?.long(name: String): Long = primitive(name)?.asString?.toLongOrNull() ?: 0L
    private fun JsonObject?.int(name: String): Int = primitive(name)?.asString?.toIntOrNull() ?: 0
  }
}
