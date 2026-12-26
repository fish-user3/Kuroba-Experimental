package com.github.k1rakishou.chan.features.reply.left

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.common.vichan.VichanPostDraft
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridChip
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridComposerController
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridTextField
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

enum class VichanReplyButton(@StringRes val nameId: Int) {
  Oekaki(R.string.gigglegrid_oekaki),
  Tegaki(R.string.drawing_tegaki),
  JsPaint(R.string.drawing_js_paint),
  Voice(R.string.gigglegrid_voice),
  Embed(R.string.vichan_embed)
}

private val THREAD_OPTIONS = listOf(
  "show_ids" to R.string.vichan_thread_show_ids,
  "images_only" to R.string.vichan_thread_images_only,
  "desktop_only" to R.string.vichan_thread_desktop_only,
  "encrypted_thread" to R.string.vichan_thread_restricted
)

@Composable
internal fun VichanReplyButtons(
  replyLayoutEnabled: Boolean,
  isNewThread: Boolean,
  draftFlow: MutableStateFlow<VichanPostDraft>,
  onButtonClicked: (VichanReplyButton) -> Unit
) {
  val draft by draftFlow.collectAsState()

  FlowRow(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    VichanReplyButton.entries.forEach { button ->
      key(button) {
        GigglegridChip(
          text = stringResource(button.nameId),
          selected = button == VichanReplyButton.Embed && draft.embedUrl.isNotEmpty(),
          enabled = replyLayoutEnabled,
          onClick = { onButtonClicked(button) }
        )
      }
    }

    GigglegridChip(
      text = stringResource(R.string.gigglegrid_poll),
      selected = draft.withPoll,
      enabled = replyLayoutEnabled,
      onClick = { draftFlow.update { it.copy(withPoll = !it.withPoll) } }
    )

    if (isNewThread) {
      THREAD_OPTIONS.forEach { (name, nameId) ->
        key(name) {
          val selected = name in draft.threadOptions

          GigglegridChip(
            text = stringResource(nameId),
            selected = selected,
            enabled = replyLayoutEnabled,
            onClick = {
              draftFlow.update {
                it.copy(threadOptions = if (selected) it.threadOptions - name else it.threadOptions + name)
              }
            }
          )
        }
      }
    }
  }

  Spacer(modifier = Modifier.height(4.dp))
}

class VichanEmbedComposerController(
  context: Context,
  initialValue: String?,
  onChanged: (String?) -> Unit
) : GigglegridComposerController<String>(context, initialValue, onChanged) {
  private var url by mutableStateOf(initialValue.orEmpty())

  override val title: String = getString(R.string.vichan_embed)

  override fun createValue(): String? {
    val embedUrl = VichanPostDraft.parseEmbedUrl(url)
    if (embedUrl == null) {
      showErrorToast(getString(R.string.vichan_embed_bad_url))
    }
    return embedUrl
  }

  @Composable
  override fun ColumnScope.BuildFields() {
    GigglegridTextField(
      value = url,
      label = getString(R.string.vichan_embed_description),
      maxLength = VichanPostDraft.MAX_EMBED_URL_LENGTH,
      onValueChange = { url = it }
    )
  }
}
