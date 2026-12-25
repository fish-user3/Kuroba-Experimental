package com.github.k1rakishou.chan.core.image.loader

import com.github.k1rakishou.chan.core.site.Site
import com.github.k1rakishou.common.suspendCall
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.internal.closeQuietly

/**
 * Tries the other possible urls of the image (see SiteEndpoints.imageUrlCandidates) when there is nothing at [url].
 * */
suspend fun OkHttpClient.requestSiteImage(site: Site?, url: HttpUrl): Response {
  val candidates = site?.endpoints?.imageUrlCandidates(url) ?: listOf(url)

  var response = requestImage(site, candidates.first())
  for (candidate in candidates.drop(1)) {
    if (response.code != 404) {
      break
    }

    response.closeQuietly()
    response = requestImage(site, candidate)
  }

  if (response.isSuccessful && candidates.size > 1) {
    site?.endpoints?.onImageUrlFound(url, response.request.url)
  }

  return response
}

private suspend fun OkHttpClient.requestImage(site: Site?, url: HttpUrl): Response {
  val requestBuilder = Request.Builder()
    .url(url)
    .get()

  site?.requestModifier?.modifyGenericRequest(site, requestBuilder)
  return suspendCall(requestBuilder.build())
}
