package com.github.k1rakishou.chan.features.gigglegrid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeCard
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeIcon
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeProgressIndicator
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextField
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme

/**
 * Those that don't fit are moved to the next line instead of being squeezed.
 * */
@Composable
internal fun ColumnScope.GigglegridDialogButtons(content: @Composable () -> Unit) {
  FlowRow(
    modifier = Modifier.align(Alignment.End),
    horizontalArrangement = Arrangement.End
  ) {
    content()
  }
}

@Composable
internal fun GigglegridChip(
  text: String,
  modifier: Modifier = Modifier,
  selected: Boolean = false,
  enabled: Boolean = true,
  onRemove: (() -> Unit)? = null,
  onClick: () -> Unit
) {
  val chanTheme = LocalChanTheme.current

  KurobaComposeCard(
    modifier = modifier
      .wrapContentHeight()
      .wrapContentWidth(),
    shape = remember { RoundedCornerShape(4.dp) },
    elevation = 0.dp
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      KurobaComposeText(
        modifier = Modifier
          .weight(weight = 1f, fill = false)
          .kurobaClickable(enabled = enabled, bounded = true, onClick = onClick)
          .padding(vertical = 6.dp, horizontal = 10.dp),
        text = text,
        color = if (selected) chanTheme.accentColorCompose else null,
        fontSize = 14.ktu.fixedSize(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        enabled = enabled
      )

      if (onRemove != null) {
        KurobaComposeIcon(
          modifier = Modifier
            .size(28.dp)
            .kurobaClickable(enabled = enabled, onClick = onRemove)
            .padding(4.dp),
          drawableId = R.drawable.ic_clear_white_24dp
        )
      }
    }
  }
}

@Composable
internal fun GigglegridTextField(
  value: String,
  label: String,
  modifier: Modifier = Modifier,
  maxLength: Int = 100,
  keyboardType: KeyboardType = KeyboardType.Text,
  onValueChange: (String) -> Unit
) {
  Column(modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
    KurobaComposeText(
      text = label,
      color = LocalChanTheme.current.textColorSecondaryCompose,
      fontSize = 12.ktu
    )
    KurobaComposeTextField(
      modifier = Modifier.fillMaxWidth(),
      value = value,
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
      onValueChange = { newValue -> onValueChange(newValue.take(maxLength)) }
    )
    Spacer(modifier = Modifier.height(8.dp))
  }
}

/**
 * Shown instead of a list while there is nothing to show.
 * */
@Composable
internal fun GigglegridListStatus(modifier: Modifier, error: String?, isLoading: Boolean, onRetry: () -> Unit) {
  Box(modifier = modifier, contentAlignment = Alignment.Center) {
    when {
      isLoading -> KurobaComposeProgressIndicator(modifier = Modifier.size(42.dp))
      error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
        KurobaComposeText(text = error, textAlign = TextAlign.Center, maxLines = 6, overflow = TextOverflow.Ellipsis)
        KurobaComposeTextBarButton(text = stringResource(R.string.retry), onClick = onRetry)
      }
      else -> KurobaComposeText(text = stringResource(R.string.gigglegrid_nothing_found))
    }
  }
}
