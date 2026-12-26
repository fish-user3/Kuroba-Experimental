package com.github.k1rakishou.chan.features.gigglegrid

import android.app.Application
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridOwnVotes
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostingClient
import com.github.k1rakishou.model.data.descriptor.BoardDescriptor
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import com.github.k1rakishou.model.data.descriptor.PostDescriptor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GigglegridLiveUpdatesTest {
  private val server = MockWebServer()
  private val thread = ChanDescriptor.ThreadDescriptor.create(BoardDescriptor.create("Chud.win", "chud"), 100L)
  private val visibleThread = MutableStateFlow<ChanDescriptor.ThreadDescriptor?>(null)
  private val requests = CopyOnWriteArrayList<String>()
  private var reloads = 0
  private val updatedPosts = mutableListOf<Long>()
  private var liveUpdatesEnabled = true

  private val features by lazy {
    val client = GigglegridPostingClient(
      baseUrl = server.url("/"),
      cookieStorage = object : GigglegridPostingClient.CookieStorage {
        override suspend fun load(host: String): String? = null
        override suspend fun save(host: String, cookies: String) = Unit
      },
      okHttpClient = { OkHttpClient() },
      modifyRequest = {}
    )
    return@lazy GigglegridFeatures({ server.url("/") }, { client }, GigglegridOwnVotes({ null }, { _, _ -> }))
  }

  private val liveUpdates = GigglegridLiveUpdates(
    visibleThread = visibleThread,
    callback = object : GigglegridLiveUpdates.Callback {
      override fun features(threadDescriptor: ChanDescriptor.ThreadDescriptor) = this@GigglegridLiveUpdatesTest.features
      override fun isWatching(): Boolean = true
      override fun postsCount(threadDescriptor: ChanDescriptor.ThreadDescriptor): Int = 1
      override fun canReload(): Boolean = true
      override fun reloadThread() {
        reloads++
      }
      override suspend fun showUpdatedPosts(postDescriptors: List<PostDescriptor>) {
        updatedPosts += postDescriptors.map { postDescriptor -> postDescriptor.postNo }
      }
    }
  )

  init {
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request.path!!
        return when (request.path) {
          "/api/v1/site-config" -> MockResponse().setBody("""{"live_updates_enabled":$liveUpdatesEnabled}""")
          "/api/v1/boards" -> MockResponse().setBody("""{"boards":[{"slug":"chud"}]}""")
          else -> MockResponse()
            .setHeader("Content-Type", "text/event-stream")
            .setBody(
              "event: connected\ndata: {}\n\n" +
                "data: {\"type\":\"post_created\",\"post\":{\"post_no\":106}}\n\n".repeat(20)
            )
        }
      }
    }
  }

  @After
  fun tearDown() {
    server.shutdown()
  }

  @Test
  fun `only the visible thread is listened to and it is not reloaded for every post`() = runBlocking {
    val job = launch { liveUpdates.run() }
    delay(200)
    assertEquals(emptyList<String>(), requests)

    visibleThread.value = thread
    withTimeout(10_000) {
      while (reloads == 0) {
        delay(50)
      }
    }
    assertEquals(1, reloads)
    assertTrue(updatedPosts.isNotEmpty() && updatedPosts.all { postNo -> postNo == 106L })
    assertTrue("/api/v1/boards/chud/threads/100/events" in requests)

    visibleThread.value = null
    delay(200)
    val requestsCount = requests.size
    delay(2_000)
    assertEquals(requestsCount, requests.size)
    job.cancel()
  }

  @Test
  fun `nothing is listened to when the site has turned it off`() = runBlocking {
    liveUpdatesEnabled = false
    visibleThread.value = thread
    val job = launch { liveUpdates.run() }
    delay(1_000)
    assertEquals(setOf("/api/v1/site-config", "/api/v1/boards"), requests.toSet())
    job.cancel()
  }

  @Test
  fun `big threads are reloaded less often`() {
    assertEquals(3_000L, GigglegridLiveUpdates.reloadInterval(0))
    assertEquals(8_000L, GigglegridLiveUpdates.reloadInterval(500))
    assertEquals(20_000L, GigglegridLiveUpdates.reloadInterval(100_000))
  }
}
