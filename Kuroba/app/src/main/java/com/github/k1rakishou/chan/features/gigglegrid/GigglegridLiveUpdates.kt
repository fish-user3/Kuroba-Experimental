package com.github.k1rakishou.chan.features.gigglegrid

import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridThreadEvent
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Updates the thread that is on the screen as soon as the site tells that something has changed. The usual updating by
 * a timer goes on, so nothing is lost when the site can't be listened to.
 *
 * Must only be used on the main thread.
 * */
class GigglegridLiveUpdates(
  private val visibleThread: Flow<ChanDescriptor.ThreadDescriptor?>,
  private val callback: Callback,
  private val currentTime: () -> Long = { System.currentTimeMillis() }
) {

  suspend fun run() {
    visibleThread.distinctUntilChanged().collectLatest { threadDescriptor ->
      val features = threadDescriptor?.let { callback.features(it) }
        ?: return@collectLatest

      try {
        watch(threadDescriptor, features)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Exception) {
        // The thread still can be refreshed without them
        Logger.error(TAG, error) { "Live updates of $threadDescriptor have failed" }
      }
    }
  }

  private suspend fun watch(threadDescriptor: ChanDescriptor.ThreadDescriptor, features: GigglegridFeatures) = coroutineScope {
    val changes = Channel<Unit>(Channel.CONFLATED)
    val changedPosts = mutableSetOf<PostDescriptor>()
    var reloadNeeded = false
    var wasConnected = false

    launch { listen(threadDescriptor, features) }

    launch {
      features.postsVotedFor.collect { postDescriptor ->
        changedPosts += postDescriptor
        changes.trySend(Unit)
      }
    }

    launch {
      features.threadEvents.collect { (eventThread, event) ->
        if (eventThread != threadDescriptor) {
          return@collect
        }

        when (event) {
          is GigglegridThreadEvent.Connected -> {
            // Something could have happened while there was no connection
            reloadNeeded = reloadNeeded || wasConnected
            wasConnected = true
          }
          is GigglegridThreadEvent.PostsChanged -> {
            reloadNeeded = true
            event.postNo?.let { postNo -> changedPosts += PostDescriptor.create(threadDescriptor, postNo) }
          }
          is GigglegridThreadEvent.PollUpdated -> changedPosts += PostDescriptor.create(threadDescriptor, event.postNo)
          is GigglegridThreadEvent.VoiceChatUpdated -> changedPosts += PostDescriptor.create(threadDescriptor, event.postNo)
          is GigglegridThreadEvent.GameUpdated -> changedPosts += PostDescriptor.create(threadDescriptor, event.postNo)
          is GigglegridThreadEvent.PlayerUpdated -> {
            changedPosts += PostDescriptor.create(threadDescriptor, threadDescriptor.threadNo)
          }
        }
        changes.trySend(Unit)
      }
    }

    var lastReloadAt = 0L

    while (changes.receiveCatching().isSuccess) {
      delay(DEBOUNCE_MS)

      if (changedPosts.isNotEmpty()) {
        val posts = changedPosts.toList()
        changedPosts.clear()
        callback.showUpdatedPosts(posts)
      }

      if (!reloadNeeded) {
        continue
      }

      val waitTime = lastReloadAt + reloadInterval(callback.postsCount(threadDescriptor)) - currentTime()
      if (waitTime > 0 || !callback.canReload()) {
        // Meanwhile other posts can be updated
        launch {
          delay(waitTime.coerceIn(DEBOUNCE_MS, MAX_RELOAD_INTERVAL_MS))
          changes.trySend(Unit)
        }
        continue
      }

      reloadNeeded = false
      lastReloadAt = currentTime()
      callback.reloadThread()
    }
  }

  private suspend fun listen(threadDescriptor: ChanDescriptor.ThreadDescriptor, features: GigglegridFeatures) {
    val liveUpdates = try {
      features.boardFeatures(threadDescriptor.boardCode())?.liveUpdates == true
    } catch (error: IOException) {
      Logger.error(TAG) { "Failed to load features of $threadDescriptor: ${error.message}" }
      return
    }

    if (!liveUpdates) {
      return
    }

    // It's not loaded yet when it has just been opened
    while (!callback.isWatching()) {
      delay(NOT_WATCHING_DELAY_MS)
    }

    features.listenForThreadEvents(threadDescriptor)
  }

  interface Callback {
    fun features(threadDescriptor: ChanDescriptor.ThreadDescriptor): GigglegridFeatures?

    /**
     * @return false if the thread is closed or the user doesn't want it to be updated automatically
     * */
    fun isWatching(): Boolean
    fun postsCount(threadDescriptor: ChanDescriptor.ThreadDescriptor): Int
    fun canReload(): Boolean
    fun reloadThread()
    suspend fun showUpdatedPosts(postDescriptors: List<PostDescriptor>)
  }

  companion object {
    private const val TAG = "GigglegridLiveUpdates"
    private const val DEBOUNCE_MS = 500L
    private const val NOT_WATCHING_DELAY_MS = 2_000L
    private const val MIN_RELOAD_INTERVAL_MS = 3_000L
    private const val MAX_RELOAD_INTERVAL_MS = 20_000L

    // The whole thread is loaded every time
    internal fun reloadInterval(postsCount: Int): Long {
      return (MIN_RELOAD_INTERVAL_MS + postsCount * 10L).coerceAtMost(MAX_RELOAD_INTERVAL_MS)
    }
  }
}
