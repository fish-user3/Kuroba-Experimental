package com.github.k1rakishou.chan.core.manager

import androidx.annotation.GuardedBy
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.features.webview.WebViewTaskResult
import com.github.k1rakishou.chan.features.webview.task.AbstractWebViewTask
import com.github.k1rakishou.chan.features.webview.task.Chan8MoePowBlockTask
import com.github.k1rakishou.chan.features.webview.task.CloudFlareTask
import com.github.k1rakishou.chan.features.webview.task.DvachAntispamTask
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.FirewallType
import com.github.k1rakishou.common.domainOrHost
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.common.rethrowCancellationException
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class FirewallBypassManager(
  private val appScope: CoroutineScope,
  private val siteManager: SiteManager,
  private val webViewTaskManager: WebViewTaskManager
) {
  @GuardedBy("itself")
  private val firewallSiteInfoMap = mutableMapOf<String, FirewallSiteInfo>()
  @GuardedBy("itself")
  private val hostLastTimeCheck = mutableMapOf<String, LastCheck>()

  // All checks share the same WebView, so only one can be shown at a time. None of them can be skipped because there are
  // requests waiting for them.
  private val showScreenMutex = Mutex()

  suspend fun removeHostTimeCheckByChanDescriptor(chanDescriptor: ChanDescriptor) {
    siteManager.awaitUntilInitialized()

    val domainOrHost = siteManager.bySiteDescriptorAndActive(chanDescriptor.siteDescriptor())
      ?.urlHandler
      ?.desktopUrl(chanDescriptor, null, null)
      ?.toHttpUrlOrNull()
      ?.domainOrHost()

    Logger.debug(TAG) { "removeHostTimeCheckByChanDescriptor(${chanDescriptor}) -> '${domainOrHost}'" }

    if (domainOrHost.isNullOrBlank()) {
      return
    }

    synchronized(hostLastTimeCheck) { hostLastTimeCheck.remove(domainOrHost) }
  }

  fun onFirewallDetected(
    firewallType: FirewallType,
    urlToOpen: HttpUrl,
    onFinished: (success: Boolean) -> Unit
  ) {
    val domainOrHost = urlToOpen.domainOrHost()

    var lastCheckSucceeded = false

    val showShowFirewallBypassScreen = synchronized(firewallSiteInfoMap) {
      val existingSiteInfo = firewallSiteInfoMap[domainOrHost]
      if (existingSiteInfo != null) {
        existingSiteInfo.addWaiter(onFinished)
        return@synchronized ShowShowFirewallBypassScreen.WaitForExistingOne
      }

      val now = System.currentTimeMillis()
      val lastCheck = synchronized(hostLastTimeCheck) { hostLastTimeCheck[domainOrHost] }
      val lastTimeChecked = lastCheck?.time ?: 0L

      if (now - lastTimeChecked < FIREWALL_CHECK_TIMEOUT_MS) {
        Logger.verbose(TAG) {
          "onFirewallDetected(${firewallType}, ${urlToOpen}) skipping because screen was shown not long ago " +
                  "(timeDelta: ${now - lastTimeChecked})"
        }

        // The request was sent with the old cookies while the check was finishing, it only needs to be sent again
        lastCheckSucceeded = firewallType == FirewallType.Cloudflare && lastCheck?.success == true
        return@synchronized ShowShowFirewallBypassScreen.DoNotShow
      }

      firewallSiteInfoMap[domainOrHost] = FirewallSiteInfo(onFinished)

      return@synchronized ShowShowFirewallBypassScreen.Show
    }

    when (showShowFirewallBypassScreen) {
      ShowShowFirewallBypassScreen.WaitForExistingOne -> {
        return
      }
      ShowShowFirewallBypassScreen.DoNotShow -> {
        onFinished.invoke(lastCheckSucceeded)
        return
      }
      ShowShowFirewallBypassScreen.Show -> {
        // no-op
      }
    }

    Logger.debug(TAG) {
      "onFirewallDetected(${firewallType}, '${urlToOpen}') Sending event to show SiteFirewallBypassController"
    }

    appScope.launch(Dispatchers.Main) {
      var success = false

      try {
        Logger.debug(TAG) {
          "onFirewallDetected(${firewallType}, '${urlToOpen}') Waiting for result from SiteFirewallBypassController..."
        }

        val resultWaiter = CompletableDeferred<WebViewTaskResult>()

        val webViewTask = when (firewallType) {
          FirewallType.Cloudflare -> {
            CloudFlareTask(
              headerTitleText = getString(R.string.firewall_check_header_title, firewallType.name),
              loadable = AbstractWebViewTask.Loadable.Url(urlToOpen),
              invokerWaiter = resultWaiter
            )
          }
          FirewallType.DvachAntiSpam -> {
            DvachAntispamTask(
              headerTitleText = getString(R.string.firewall_check_header_title, firewallType.name),
              loadable = AbstractWebViewTask.Loadable.Url(urlToOpen),
              invokerWaiter = resultWaiter
            )
          }
          FirewallType.Chan8MoePowBlock -> {
            Chan8MoePowBlockTask(
              headerTitleText = getString(R.string.firewall_check_header_title, firewallType.name),
              loadable = AbstractWebViewTask.Loadable.Url(urlToOpen),
              invokerWaiter = resultWaiter
            )
          }
          FirewallType.YandexSmartCaptcha -> {
            error("Handled in ImageSearchController")
          }
        }

        success = showScreenMutex.withLock { webViewTaskManager.performWebViewTask(webViewTask).isSuccess }

        Logger.debug(TAG) {
          "onFirewallDetected(${firewallType}, '${urlToOpen}') Waiting for result from " +
                  "SiteFirewallBypassController... done, success: ${success}"
        }
      } catch (error: Throwable) {
        Logger.error(TAG) {
          "onFirewallDetected(${firewallType}, '${urlToOpen}') Waiting for result from " +
                  "SiteFirewallBypassController... done, error: ${error.errorMessageOrClassName()}"
        }

        error.rethrowCancellationException()
      } finally {
        synchronized(firewallSiteInfoMap) {
          firewallSiteInfoMap.remove(domainOrHost)
            ?.onFinished(success)

          synchronized(hostLastTimeCheck) {
            hostLastTimeCheck[domainOrHost] = LastCheck(System.currentTimeMillis(), success)
          }
        }
      }
    }
  }

  enum class ShowShowFirewallBypassScreen {
    Show,
    WaitForExistingOne,
    DoNotShow
  }

  class FirewallSiteInfo(
    waiter: (Boolean) -> Unit
  ) {
    @GuardedBy("this")
    private val waiters = mutableListOf<(Boolean) -> Unit>()

    init {
      waiters += waiter
    }

    @Synchronized
    fun addWaiter(waiter: (Boolean) -> Unit) {
      waiters += waiter
    }

    @Synchronized
    fun onFinished(success: Boolean) {
      waiters.forEach { waiter -> waiter.invoke(success) }
      waiters.clear()
    }
  }

  private data class LastCheck(
    val time: Long,
    val success: Boolean
  )

  companion object {
    private const val TAG = "FirewallBypassManager"
    private const val FIREWALL_CHECK_TIMEOUT_MS = 10_000L
  }

}