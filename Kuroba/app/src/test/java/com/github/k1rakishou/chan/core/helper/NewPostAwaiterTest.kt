package com.github.k1rakishou.chan.core.helper

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NewPostAwaiterTest {
  private var reloads = 0

  @Test
  fun `one reload is enough when the post is already there`() = runTest {
    NewPostAwaiter(isPostLoaded = { reloads >= 1 }, isThreadOpened = { true }, reload = { ++reloads }).reloadUntilLoaded()
    assertEquals(1, reloads)
  }

  @Test
  fun `reloads while the site sends the old thread`() = runTest {
    NewPostAwaiter(isPostLoaded = { reloads >= 3 }, isThreadOpened = { true }, reload = { ++reloads }).reloadUntilLoaded()
    assertEquals(3, reloads)
  }

  @Test
  fun `gives up when the post never appears`() = runTest {
    NewPostAwaiter(isPostLoaded = { false }, isThreadOpened = { true }, reload = { ++reloads }).reloadUntilLoaded()
    assertEquals(1 + NewPostAwaiter.RELOAD_DELAYS_MS.size, reloads)
    assertTrue(currentTime < 60_000L)
  }

  @Test
  fun `stops when another thread was opened`() = runTest {
    NewPostAwaiter(isPostLoaded = { false }, isThreadOpened = { reloads < 2 }, reload = { ++reloads }).reloadUntilLoaded()
    assertEquals(2, reloads)
  }
}
