package com.github.k1rakishou.chan.core.helper

import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.delay

/**
 * Some sites keep sending the old version of a thread for a while after a new post was made in it. This one reloads the
 * thread a few times until the post is there so that the user doesn't have to do it.
 * */
class NewPostAwaiter(
  private val isPostLoaded: () -> Boolean,
  private val isThreadOpened: () -> Boolean,
  private val reload: () -> Unit
) {

  suspend fun reloadUntilLoaded() {
    reload()

    for (delayMs in RELOAD_DELAYS_MS) {
      delay(delayMs)

      if (!isThreadOpened() || isPostLoaded()) {
        return
      }

      Logger.d(TAG, "The new post is still not there, reloading again")
      reload()
    }
  }

  companion object {
    private const val TAG = "NewPostAwaiter"

    internal val RELOAD_DELAYS_MS = longArrayOf(2_500, 4_000, 6_000, 10_000, 15_000)
  }
}
