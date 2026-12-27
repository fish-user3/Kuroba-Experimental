package com.github.k1rakishou.chan.core.loader.impl

import android.content.Context
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import coil.memory.MemoryCache
import com.github.k1rakishou.chan.core.base.okhttp.ProxiedOkHttpClient
import com.github.k1rakishou.chan.core.cache.CacheFileType
import com.github.k1rakishou.chan.core.image.loader.KurobaImageLoader
import com.github.k1rakishou.chan.core.image.loader.KurobaImageSize
import com.github.k1rakishou.chan.core.loader.LoaderResult
import com.github.k1rakishou.chan.core.loader.OnDemandContentLoader
import com.github.k1rakishou.chan.core.loader.PostLoaderData
import com.github.k1rakishou.chan.core.manager.ChanThreadManager
import com.github.k1rakishou.chan.features.embed.AddedTextSpan
import com.github.k1rakishou.chan.features.embed.EmbedPreviewDrawable
import com.github.k1rakishou.chan.features.embed.LinkEmbed
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.dp
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.shouldLoadForNetworkType
import com.github.k1rakishou.chan.utils.BackgroundUtils
import com.github.k1rakishou.common.parallelForEach
import com.github.k1rakishou.common.suspendCall
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.core_spannable.PostLinkable
import com.github.k1rakishou.model.data.post.LoaderType
import com.github.k1rakishou.v2.KurobaSettings
import dagger.Lazy
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Shows previews below the links to YouTube and catbox. Tapping them does the same as tapping the link.
 *
 * Must be executed after [PostExtraContentLoader] because that one rebuilds the comment from scratch. All loaders share
 * one timeout, so this one is the last and has a shorter timeout of its own.
 * */
class LinkEmbedLoader(
  private val appContext: Context,
  private val kurobaSettings: KurobaSettings,
  private val chanThreadManager: Lazy<ChanThreadManager>,
  private val kurobaImageLoader: Lazy<KurobaImageLoader>,
  private val proxiedOkHttpClient: Lazy<ProxiedOkHttpClient>
) : OnDemandContentLoader(LoaderType.LinkEmbedLoader) {
  // Otherwise the same file would be downloaded again every time the post is scrolled into view
  private val failedPreviews = ConcurrentHashMap<LinkEmbed, Long>()

  override suspend fun isCached(postLoaderData: PostLoaderData): Boolean {
    return embedsToShow(postLoaderData).values
      .mapNotNull { embed -> embed.previewUrl }
      .all { url -> isCached(url) }
  }

  override suspend fun startLoading(postLoaderData: PostLoaderData): LoaderResult {
    BackgroundUtils.ensureBackgroundThread()

    val embeds = embedsToShow(postLoaderData)
    if (embeds.isEmpty()) {
      return rejected()
    }

    val previews = parallelForEach(embeds.entries) { (linkable, embed) ->
      loadPreviewOrTimeout(embed)?.let { preview -> linkable to preview }
    }
      .filterNotNull()
      .toMap()

    if (previews.isEmpty()) {
      return failed()
    }

    // The post might have been replaced while we were loading the images
    val post = chanThreadManager.get().getPost(postLoaderData.postDescriptor)
      ?: return rejected()

    post.postComment.updateCurrentComment { comment -> insertPreviews(comment, previews) }
    return succeeded(needUpdateView = true)
  }

  override fun cancelLoading(postLoaderData: PostLoaderData) {
    // The images are small, no need to cancel anything
  }

  private suspend fun embedsToShow(postLoaderData: PostLoaderData): Map<PostLinkable, LinkEmbed> {
    val application = kurobaSettings.application
    if (postLoaderData.catalogMode || application.textOnly.read() || application.hideImages.read()) {
      return emptyMap()
    }

    if (!shouldLoadForNetworkType(application.showLinkEmbeds.read())) {
      return emptyMap()
    }

    val comment = chanThreadManager.get().getPost(postLoaderData.postDescriptor)?.postComment?.comment() as? Spanned
    if (comment == null || comment.getSpans(0, comment.length, EmbedSpan::class.java).isNotEmpty()) {
      return emptyMap()
    }

    val embeds = linkedMapOf<PostLinkable, LinkEmbed>()
    comment.getSpans(0, comment.length, PostLinkable::class.java)
      .filter { linkable -> linkable.type == PostLinkable.Type.LINK && !isInSpoiler(comment, linkable) }
      .forEach { linkable ->
        val embed = (linkable.linkableValue as? PostLinkable.Value.StringValue)
          ?.let { link -> LinkEmbed.of(link.value.toString()) }

        // The same link may be in the post many times
        if (embed != null && embed !in embeds.values && embeds.size < MAX_EMBEDS_PER_POST) {
          embeds[linkable] = embed
        }
      }

    return embeds
  }

  private fun isInSpoiler(comment: Spanned, linkable: PostLinkable): Boolean {
    return comment.getSpans(comment.getSpanStart(linkable), comment.getSpanEnd(linkable), PostLinkable::class.java)
      .any { other -> other.type == PostLinkable.Type.SPOILER }
  }

  private suspend fun loadPreviewOrTimeout(embed: LinkEmbed): EmbedPreviewDrawable? {
    val failedAt = failedPreviews[embed]
    if (failedAt != null && SystemClock.elapsedRealtime() - failedAt < RETRY_AFTER_MS) {
      val isDownloaded = embed.previewUrl?.let { url -> isCached(url) } == true
      if (!isDownloaded) {
        return null
      }
    }

    val preview = withTimeoutOrNull(LOAD_TIMEOUT_MS) { loadPreview(embed) }
    if (preview == null) {
      Logger.debug(TAG) { "No preview of ${embed.previewUrl?.host}" }
      failedPreviews[embed] = SystemClock.elapsedRealtime()
    } else {
      failedPreviews.remove(embed)
    }
    return preview
  }

  private suspend fun loadPreview(embed: LinkEmbed): EmbedPreviewDrawable? {
    val bitmap = embed.previewUrl?.let { url ->
      if (embed is LinkEmbed.Catbox && !isCached(url) && !isSmallEnough(url)) {
        return null
      }

      kurobaImageLoader.get().loadFromNetwork(
        context = appContext,
        url = url.toString(),
        memoryCacheKey = MemoryCache.Key("link_embed_$url"),
        cacheFileType = CacheFileType.Other,
        imageSize = KurobaImageSize.FixedImageSize(MAX_WIDTH, MAX_HEIGHT)
      ).valueOrNull()?.bitmap ?: return null
    }

    return EmbedPreviewDrawable(bitmap, embed.isPlayable, MAX_WIDTH, MAX_HEIGHT)
  }

  private suspend fun isCached(url: HttpUrl): Boolean {
    return kurobaImageLoader.get().isImageCachedOnDisk(CacheFileType.Other, url.toString())
  }

  // Catbox has no thumbnails and its files may have hundreds of megabytes
  private suspend fun isSmallEnough(url: HttpUrl): Boolean {
    return try {
      proxiedOkHttpClient.get().okHttpClient()
        .suspendCall(Request.Builder().url(url).head().build())
        .use { response ->
          val size = response.header("Content-Length")?.toLongOrNull()
          response.isSuccessful && size != null && size <= MAX_FILE_SIZE
        }
    } catch (error: IOException) {
      Logger.error(TAG) { "Failed to get the size of a file: ${error.message}" }
      false
    }
  }

  private fun insertPreviews(comment: CharSequence, previews: Map<PostLinkable, EmbedPreviewDrawable>): CharSequence {
    val builder = SpannableStringBuilder(comment)

    previews.forEach { (linkable, preview) ->
      val end = builder.getSpanEnd(linkable)
      if (end < 0) {
        return@forEach
      }

      // The second one is replaced by the picture
      val text = SpannableStringBuilder("\n\uFFFC")
      if (end < builder.length && builder[end] != '\n') {
        text.append('\n')
      }
      text.setSpan(ImageSpan(preview), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      text.setSpan(
        PostLinkable(linkable.key, linkable.linkableValue, linkable.type, revealTextSpoilers = false),
        1,
        2,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
      )
      text.setSpan(EmbedSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      builder.insert(end, text)
    }

    return builder
  }

  private class EmbedSpan : AddedTextSpan()

  companion object {
    private const val TAG = "LinkEmbedLoader"
    private const val MAX_EMBEDS_PER_POST = 4
    private const val LOAD_TIMEOUT_MS = 10_000L
    private const val RETRY_AFTER_MS = 60_000L
    private const val MAX_FILE_SIZE = 5L * 1024 * 1024
    private val MAX_WIDTH = dp(200f)
    private val MAX_HEIGHT = dp(150f)
  }
}
