package com.github.k1rakishou.chan.core.loader.impl

import com.github.k1rakishou.chan.core.loader.LoaderResult
import com.github.k1rakishou.chan.core.loader.OnDemandContentLoader
import com.github.k1rakishou.chan.core.loader.PostLoaderData
import com.github.k1rakishou.chan.core.manager.ChanThreadManager
import com.github.k1rakishou.chan.core.manager.SiteManager
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.BaseGigglegridSite
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridPostExtrasText
import com.github.k1rakishou.chan.utils.BackgroundUtils
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import com.github.k1rakishou.model.data.post.ChanPost
import com.github.k1rakishou.model.data.post.LoaderType
import dagger.Lazy
import java.io.IOException

/**
 * Adds polls, voice chats, scores and so on to the posts. The 4chan compatible api of the site doesn't have them.
 *
 * Must be executed after the loaders that change the comment.
 * */
class GigglegridPostExtrasLoader(
  private val chanThreadManager: Lazy<ChanThreadManager>,
  private val siteManager: Lazy<SiteManager>,
  private val extrasText: GigglegridPostExtrasText
) : OnDemandContentLoader(LoaderType.GigglegridPostExtrasLoader) {
  @Volatile
  private var retryAt = 0L

  override suspend fun isCached(postLoaderData: PostLoaderData): Boolean {
    val site = site(postLoaderData.postDescriptor)
      ?: return true

    return site.features.hasFreshPostExtras(chanDescriptor(postLoaderData), postLoaderData.postDescriptor.postNo)
  }

  override suspend fun startLoading(postLoaderData: PostLoaderData): LoaderResult {
    BackgroundUtils.ensureBackgroundThread()

    val postDescriptor = postLoaderData.postDescriptor
    val site = site(postDescriptor)
      ?: return rejected()

    if (System.currentTimeMillis() < retryAt) {
      return failed()
    }

    try {
      // Makes sure that the post's menu knows what the board supports
      site.features.boardFeatures(postDescriptor.boardDescriptor().boardCode)
    } catch (error: IOException) {
      Logger.error(TAG) { "Failed to load features of ${postDescriptor.boardDescriptor()}: ${error.message}" }
      // Don't try again for every post
      retryAt = System.currentTimeMillis() + RETRY_DELAY_MS
      return failed()
    }

    site.features.ownVotes.load(postDescriptor.boardDescriptor().boardCode)
    site.features.postExtras(chanDescriptor(postLoaderData), postDescriptor.postNo)

    val post = chanThreadManager.get().getPost(postDescriptor)
      ?: return rejected()

    return if (update(post, postLoaderData.catalogMode)) succeeded(needUpdateView = true) else rejected()
  }

  override fun cancelLoading(postLoaderData: PostLoaderData) {
    // One request is shared between all posts
  }

  /**
   * Shows what is already loaded.
   *
   * @return true if the comment of the [post] was changed
   * */
  fun update(post: ChanPost, isCatalog: Boolean): Boolean {
    val site = site(post.postDescriptor)
      ?: return false

    val chanDescriptor = chanDescriptor(post.postDescriptor, isCatalog)
    val extras = site.features.loadedPostExtras(chanDescriptor, post.postDescriptor.postNo)
    val ownVote = site.features.ownVotes.loadedVote(post.postDescriptor)
    val postUrl = site.urlHandler.desktopUrl(post.postDescriptor.descriptor, post.postDescriptor.postNo, null).orEmpty()

    val oldComment = post.postComment.comment()
    val newComment = extrasText.apply(oldComment, extras, postUrl, isCatalog, ownVote)
    if (oldComment.toString() == newComment.toString()) {
      return false
    }

    post.postComment.updateCurrentComment { comment -> extrasText.apply(comment, extras, postUrl, isCatalog, ownVote) }
    return true
  }

  private fun site(postDescriptor: PostDescriptor): BaseGigglegridSite? {
    return siteManager.get().bySiteDescriptorAndActive(postDescriptor.siteDescriptor()) as? BaseGigglegridSite
  }

  private fun chanDescriptor(postLoaderData: PostLoaderData): ChanDescriptor {
    return chanDescriptor(postLoaderData.postDescriptor, postLoaderData.catalogMode)
  }

  private fun chanDescriptor(postDescriptor: PostDescriptor, isCatalog: Boolean): ChanDescriptor {
    if (isCatalog) {
      return ChanDescriptor.CatalogDescriptor.create(postDescriptor.boardDescriptor())
    }

    return postDescriptor.threadDescriptor()
  }

  companion object {
    private const val TAG = "GigglegridPostExtrasLoader"
    private const val RETRY_DELAY_MS = 10_000L
  }
}
