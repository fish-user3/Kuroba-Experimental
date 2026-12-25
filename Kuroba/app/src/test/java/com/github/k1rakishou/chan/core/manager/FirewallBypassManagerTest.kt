package com.github.k1rakishou.chan.core.manager

import android.app.Application
import android.os.Looper
import com.github.k1rakishou.chan.features.webview.WebViewTaskResult
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils
import com.github.k1rakishou.common.AndroidUtils
import com.github.k1rakishou.common.FirewallType
import com.nhaarman.mockitokotlin2.any
import com.nhaarman.mockitokotlin2.mock
import com.nhaarman.mockitokotlin2.whenever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FirewallBypassManagerTest {
  private var tasksCount = 0
  private var taskResult: WebViewTaskResult = WebViewTaskResult.Result("cf_clearance=1", null)
  private val results = mutableListOf<String>()

  private val webViewTaskManager = mock<WebViewTaskManager>()

  private val firewallBypassManager by lazy {
    FirewallBypassManager(CoroutineScope(SupervisorJob()), mock(), webViewTaskManager)
  }

  @Before
  fun setup() {
    val application = RuntimeEnvironment.getApplication()
    AndroidUtils.init(application)
    AppModuleAndroidUtils.init(application)

    runBlocking { whenever(webViewTaskManager.performWebViewTask(any())) }.thenAnswer {
      ++tasksCount
      return@thenAnswer taskResult
    }
  }

  @Test
  fun `requests rejected at the same time share one check`() {
    detect("a", "https://soyjak.st/1.png")
    detect("b", "https://soyjak.st/2.png")
    detect("c", "https://boymoder.win/3.png")
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(listOf("a true", "b true", "c true"), results.sorted())
    assertEquals(2, tasksCount)

    // Was sent with the old cookies before the check was finished
    detect("d", "https://soyjak.st/4.png")
    assertEquals("d true", results.last())
    assertEquals(2, tasksCount)
  }

  @Test
  fun `failed check is not shown again right away`() {
    taskResult = WebViewTaskResult.Canceled
    detect("a", "https://soyjak.st/1.png")
    shadowOf(Looper.getMainLooper()).idle()
    detect("b", "https://soyjak.st/2.png")

    assertEquals(listOf("a false", "b false"), results)
    assertEquals(1, tasksCount)
  }

  private fun detect(name: String, url: String) {
    firewallBypassManager.onFirewallDetected(FirewallType.Cloudflare, url.toHttpUrl()) { success ->
      results += "$name $success"
    }
  }
}
