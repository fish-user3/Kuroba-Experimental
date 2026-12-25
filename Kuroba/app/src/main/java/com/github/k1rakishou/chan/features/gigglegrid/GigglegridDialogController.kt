package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.di.component.activity.ActivityComponent
import com.github.k1rakishou.chan.core.helper.ProxyStorage
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityManager
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeClickableIcon
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.consumeClicks
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.ui.controller.base.BaseFloatingComposeController
import com.github.k1rakishou.chan.ui.helper.RuntimePermissionsHelper
import com.github.k1rakishou.common.AppConstants
import com.github.k1rakishou.common.errorMessageOrClassName
import com.github.k1rakishou.common.resumeValueSafe
import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.inject.Inject

/**
 * Base for the windows of the features that only exist on sites with the "Gigglegrid Next" engine.
 * */
abstract class GigglegridDialogController(context: Context) : BaseFloatingComposeController(context) {
  @Inject
  lateinit var runtimePermissionsHelper: RuntimePermissionsHelper
  @Inject
  lateinit var appConstants: AppConstants
  @Inject
  lateinit var proxyStorage: ProxyStorage
  @Inject
  lateinit var applicationVisibilityManager: ApplicationVisibilityManager

  protected abstract val title: String

  final override fun injectActivityDependencies(component: ActivityComponent) {
    component.inject(this)
  }

  @Composable
  final override fun BoxScope.BuildContent() {
    val chanTheme = LocalChanTheme.current

    Column(
      modifier = Modifier
        .fillMaxWidth()
        .wrapContentHeight()
        .consumeClicks()
        .align(Alignment.Center)
        .background(chanTheme.backColorCompose)
        .padding(8.dp)
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        KurobaComposeText(
          modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
          text = title,
          fontWeight = FontWeight.SemiBold,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis
        )

        KurobaComposeClickableIcon(
          modifier = Modifier.size(32.dp),
          drawableId = R.drawable.ic_clear_white_24dp,
          onClick = { onCloseClicked() }
        )
      }

      BuildDialogContent()
    }
  }

  @Composable
  protected abstract fun ColumnScope.BuildDialogContent()

  protected open fun onCloseClicked() {
    pop()
  }

  protected suspend fun requestMicrophonePermission(): Boolean {
    val permission = android.Manifest.permission.RECORD_AUDIO
    if (runtimePermissionsHelper.hasPermission(permission)) {
      return true
    }

    val granted = suspendCancellableCoroutine<Boolean> { continuation ->
      val requested = runtimePermissionsHelper.requestPermission(permission) { granted -> continuation.resumeValueSafe(granted) }
      if (!requested) {
        continuation.resumeValueSafe(false)
      }
    }

    if (!granted) {
      showErrorToast(R.string.gigglegrid_microphone_permission_denied)
    }

    return granted
  }

  protected fun launchCatching(onError: (Throwable) -> Unit = { error -> showError(error) }, block: suspend () -> Unit): Job {
    return controllerScope.launch {
      try {
        block()
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        Logger.error(TAG, error) { "${this@GigglegridDialogController::class.java.simpleName} error" }
        onError(error)
      }
    }
  }

  protected fun showError(error: Throwable) {
    showErrorToast(error.errorMessageOrClassName())
  }

  companion object {
    private const val TAG = "GigglegridDialogController"
  }
}
