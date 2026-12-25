package com.github.k1rakishou.chan.core.site.http

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

private const val MAX_RESPONSE_SIZE = 4L * 1024 * 1024

fun OkHttpClient.withoutRedirects(): OkHttpClient {
  return newBuilder()
    .followRedirects(false)
    .followSslRedirects(false)
    .build()
}

/**
 * For small responses, so that the server can't make us load an endless one into the memory.
 * */
fun Response.limitedBodyString(maxSize: Long = MAX_RESPONSE_SIZE): String {
  if (body.source().request(maxSize + 1)) {
    throw IOException("The response of the site is too big")
  }

  return body.string()
}

/**
 * Some sites refuse to accept posts without it. Browsers always send it.
 * */
fun Request.Builder.addOriginHeader(siteUrl: HttpUrl): Request.Builder {
  // The port is only included when it's not the default one
  val origin = siteUrl.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().removeSuffix("/")
  return header("Origin", origin)
}
