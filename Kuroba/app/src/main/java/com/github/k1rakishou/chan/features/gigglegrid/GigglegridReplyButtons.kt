package com.github.k1rakishou.chan.features.gigglegrid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R

@Composable
internal fun GigglegridReplyButtons(
  replyLayoutEnabled: Boolean,
  isNewThread: Boolean,
  state: GigglegridReplyState,
  onButtonClicked: (GigglegridReplyState.Button) -> Unit
) {
  val features = state.boardFeatures
    ?: return
  val draft by state.draft.collectAsState()
  val buttons = remember(features, isNewThread) { GigglegridReplyState.buttons(features, isNewThread) }

  FlowRow(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(2.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    buttons.forEach { button ->
      key(button) {
        GigglegridChip(
          text = stringResource(button.nameId),
          selected = state.isActive(button, draft),
          enabled = replyLayoutEnabled,
          onClick = { onButtonClicked(button) }
        )
      }
    }
  }

  if (draft.gifs.isNotEmpty()) {
    Spacer(modifier = Modifier.height(4.dp))

    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(2.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      draft.gifs.forEach { gif ->
        key(gif.slug) {
          val name = gif.title.ifEmpty { gif.slug }

          GigglegridChip(
            modifier = Modifier.widthIn(max = 220.dp),
            text = if (gif.spoiler) {
              stringResource(R.string.gigglegrid_attached_gif_spoiler, name)
            } else {
              stringResource(R.string.gigglegrid_attached_gif, name)
            },
            selected = gif.spoiler,
            enabled = replyLayoutEnabled,
            onRemove = { state.updateDraft { draft -> draft.copy(gifs = draft.gifs - gif) } },
            onClick = {
              state.updateDraft { draft ->
                draft.copy(gifs = draft.gifs.map { other -> if (other == gif) other.copy(spoiler = !gif.spoiler) else other })
              }
            }
          )
        }
      }
    }
  }

  Spacer(modifier = Modifier.height(4.dp))
}
