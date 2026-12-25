package com.github.k1rakishou.chan.core.loader.impl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import coil.memory.MemoryCache
import com.github.k1rakishou.chan.core.cache.CacheFileType
import com.github.k1rakishou.chan.core.image.loader.KurobaImageLoader
import com.github.k1rakishou.chan.core.image.loader.KurobaImageSize
import com.github.k1rakishou.chan.core.loader.LoaderResult
import com.github.k1rakishou.chan.core.loader.OnDemandContentLoader
import com.github.k1rakishou.chan.core.loader.PostLoaderData
import com.github.k1rakishou.chan.core.manager.ChanThreadManager
import com.github.k1rakishou.chan.core.manager.SiteManager
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.BaseGigglegridSite
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.InlineEmote
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.sp
import com.github.k1rakishou.chan.utils.BackgroundUtils
import com.github.k1rakishou.common.parallelForEach
import com.github.k1rakishou.model.data.post.ChanPost
import com.github.k1rakishou.model.data.post.LoaderType
import com.github.k1rakishou.v2.KurobaSettings
import dagger.Lazy

/**
 * Replaces the text codes of emotes ("[laugh]") with the actual images. The text stays in the comment, so an emote that
 * couldn't be loaded is still readable and copying/quoting works as usual.
 *
 * Must be executed after [PostExtraContentLoader] because that one rebuilds the comment from scratch.
 * */
class InlineEmoteLoader(
  private val appContext: Context,
  private val kurobaSettings: KurobaSettings,
  private val chanThreadManager: Lazy<ChanThreadManager>,
  private val siteManager: Lazy<SiteManager>,
  private val kurobaImageLoader: Lazy<KurobaImageLoader>
) : OnDemandContentLoader(LoaderType.InlineEmoteLoader) {

  override suspend fun isCached(postLoaderData: PostLoaderData): Boolean {
    val post = chanThreadManager.get().getPost(postLoaderData.postDescriptor)
      ?: return true

    return emotesToLoad(post)
      .all { emote -> kurobaImageLoader.get().isImageCachedOnDisk(CacheFileType.Other, emote.imageUrl.toString()) }
  }

  override suspend fun startLoading(postLoaderData: PostLoaderData): LoaderResult {
    BackgroundUtils.ensureBackgroundThread()

    val post = chanThreadManager.get().getPost(postLoaderData.postDescriptor)
      ?: return rejected()

    val emotes = emotesToLoad(post)
    if (emotes.isEmpty()) {
      return rejected()
    }

    val bitmaps = parallelForEach(emotes) { emote -> loadEmote(emote)?.let { bitmap -> emote.code to bitmap } }
      .filterNotNull()
      .toMap()

    if (bitmaps.isEmpty()) {
      return failed()
    }

    // The post might have been replaced while we were loading the images
    val updatedPost = chanThreadManager.get().getPost(postLoaderData.postDescriptor)
      ?: return rejected()

    val emoteHeight = sp(kurobaSettings.application.fontSize.read().toFloat() * EMOTE_SIZE_RELATIVE_TO_TEXT)
    updatedPost.postComment.updateCurrentComment { comment -> insertEmotes(comment, bitmaps, emoteHeight) }

    return succeeded(needUpdateView = true)
  }

  override fun cancelLoading(postLoaderData: PostLoaderData) {
    // The images are small, no need to cancel anything
  }

  private fun emotesToLoad(post: ChanPost): List<InlineEmote> {
    val site = siteManager.get().bySiteDescriptorAndActive(post.postDescriptor.siteDescriptor()) as? BaseGigglegridSite
      ?: return emptyList()

    val comment = post.postComment.comment()
    if (comment is Spanned && comment.getSpans(0, comment.length, InlineEmoteSpan::class.java).isNotEmpty()) {
      // Already done
      return emptyList()
    }

    return InlineEmote.parse(post.postComment.originalUnparsedComment, site.currentDomain)
  }

  private suspend fun loadEmote(emote: InlineEmote): Bitmap? {
    val url = emote.imageUrl.toString()

    return kurobaImageLoader.get().loadFromNetwork(
      context = appContext,
      url = url,
      memoryCacheKey = MemoryCache.Key("inline_emote_$url"),
      cacheFileType = CacheFileType.Other,
      imageSize = KurobaImageSize.FixedImageSize(EMOTE_IMAGE_SIZE, EMOTE_IMAGE_SIZE)
    ).valueOrNull()?.bitmap
  }

  private fun insertEmotes(comment: CharSequence, bitmaps: Map<String, Bitmap>, emoteHeight: Int): CharSequence {
    val builder = SpannableStringBuilder(comment)
    var spansLeft = MAX_SPANS_PER_POST

    bitmaps.forEach { (code, bitmap) ->
      findOccurrences(comment, code, spansLeft).forEach { start ->
        spansLeft--

        val drawable = BitmapDrawable(appContext.resources, bitmap)
        val width = (emoteHeight * bitmap.width / bitmap.height.coerceAtLeast(1))
          .coerceIn(1, emoteHeight * MAX_WIDTH_TO_HEIGHT_RATIO)
        drawable.setBounds(0, 0, width, emoteHeight)

        builder.setSpan(InlineEmoteSpan(drawable), start, start + code.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
    }

    return builder
  }

  private class InlineEmoteSpan(drawable: Drawable) : ImageSpan(drawable)

  companion object {
    // Too many of them make the text slow to draw
    private const val MAX_SPANS_PER_POST = 100
    private const val EMOTE_IMAGE_SIZE = 128
    private const val EMOTE_SIZE_RELATIVE_TO_TEXT = 2.2f
    private const val MAX_WIDTH_TO_HEIGHT_RATIO = 4

    internal fun findOccurrences(text: CharSequence, code: String, maxCount: Int): List<Int> {
      return generateSequence(text.indexOf(code)) { prev -> text.indexOf(code, prev + code.length) }
        .takeWhile { index -> index >= 0 }
        .take(maxCount)
        .toList()
    }
  }
}
