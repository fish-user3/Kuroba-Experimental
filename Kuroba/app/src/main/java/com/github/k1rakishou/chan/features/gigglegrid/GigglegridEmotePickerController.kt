package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.cache.CacheFileType
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridCatalogItem
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequest
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequestData
import com.github.k1rakishou.chan.ui.compose.image.KurobaComposeImage
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.lazylist.LazyVerticalGridWithFastScroller
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName

/**
 * The window stays opened, so that multiple emotes can be inserted.
 * */
class GigglegridEmotePickerController(
  context: Context,
  private val loadEmotes: suspend () -> List<GigglegridCatalogItem>,
  private val onEmoteClicked: (GigglegridCatalogItem) -> Unit
) : GigglegridDialogController(context) {
  private var emotes by mutableStateOf<List<GigglegridCatalogItem>>(emptyList())
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)
  private var query by mutableStateOf("")

  override val title: String = getString(R.string.gigglegrid_emotes)

  override fun onCreate() {
    super.onCreate()
    load()
  }

  private fun load() {
    error = null
    isLoading = true

    launchCatching(onError = { throwable ->
      isLoading = false
      error = throwable.errorMessageOrClassName()
    }) {
      emotes = loadEmotes()
      isLoading = false
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    GigglegridTextField(value = query, label = getString(R.string.search_hint), onValueChange = { query = it })

    val foundEmotes = remember(emotes, query) { emotes.filter { emote -> emote.matches(query) } }
    if (foundEmotes.isEmpty()) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { load() }
      )
      return
    }

    LazyVerticalGridWithFastScroller(
      modifier = Modifier.fillMaxWidth().weight(weight = 1f, fill = false),
      columns = GridCells.Adaptive(76.dp),
      draggableScrollbar = false
    ) {
      items(count = foundEmotes.size, key = { index -> foundEmotes[index].slug }) { index ->
        val emote = foundEmotes[index]

        Column(
          modifier = Modifier
            .kurobaClickable(bounded = true, onClick = { onEmoteClicked(emote) })
            .padding(4.dp),
          horizontalAlignment = Alignment.CenterHorizontally
        ) {
          emote.imageUrl?.let { imageUrl ->
            KurobaComposeImage(
              modifier = Modifier.size(52.dp),
              request = remember(imageUrl) {
                ImageLoaderRequest(ImageLoaderRequestData.Url(httpUrl = imageUrl, cacheFileType = CacheFileType.Other))
              },
              controllerKey = null,
              contentScale = ContentScale.Fit
            )
          }

          KurobaComposeText(
            text = emote.label,
            fontSize = 11.ktu,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
          )
        }
      }
    }
  }
}
