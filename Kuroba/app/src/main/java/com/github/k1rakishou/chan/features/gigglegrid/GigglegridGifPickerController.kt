package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.cache.CacheFileType
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridGif
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequest
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequestData
import com.github.k1rakishou.chan.ui.compose.image.KurobaComposeImage
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.lazylist.LazyVerticalGridWithFastScroller
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/**
 * The search is done by the site. Nothing is sent to KLIPY until this window is opened, after that only the previews are
 * loaded from it, the same way the site does it.
 * */
class GigglegridGifPickerController(
  context: Context,
  private val features: GigglegridFeatures,
  private val onGifSelected: (GigglegridGif) -> Unit
) : GigglegridDialogController(context) {
  private var gifs by mutableStateOf<List<GigglegridGif>>(emptyList())
  private var categories by mutableStateOf<List<GigglegridGif.Category>>(emptyList())
  private var hasNext by mutableStateOf(false)
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)
  private var query by mutableStateOf("")

  private var page = 1
  private var loadJob: Job? = null

  override val title: String = getString(R.string.gigglegrid_gifs)

  override fun onCreate() {
    super.onCreate()

    load(nextPage = 1, delayMs = 0L)
    launchCatching(onError = { /* The search works without them */ }) { categories = features.gifCategories() }
  }

  private fun search(newQuery: String, delayMs: Long) {
    query = newQuery
    gifs = emptyList()
    load(nextPage = 1, delayMs = delayMs)
  }

  private fun load(nextPage: Int, delayMs: Long) {
    error = null
    isLoading = true
    hasNext = false

    loadJob?.cancel()
    loadJob = launchCatching(onError = { throwable ->
      isLoading = false
      error = throwable.errorMessageOrClassName()
    }) {
      delay(delayMs)

      val result = features.gifs(query, nextPage)
      page = nextPage
      gifs = (gifs + result.gifs).distinctBy { gif -> gif.slug }
      hasNext = result.hasNext && result.gifs.isNotEmpty() && gifs.size < MAX_GIFS
      isLoading = false
    }
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    GigglegridTextField(
      value = query,
      label = getString(R.string.search_hint),
      onValueChange = { newQuery ->
        if (newQuery != query) {
          search(newQuery, SEARCH_DELAY_MS)
        }
      }
    )

    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      items(count = categories.size) { index ->
        val category = categories[index]
        GigglegridChip(
          text = category.name,
          selected = category.searchTerm == query,
          onClick = { search(category.searchTerm, 0L) }
        )
      }
    }

    if (gifs.isEmpty()) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(240.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { load(nextPage = 1, delayMs = 0L) }
      )
    } else {
      BuildGifs()
    }

    KurobaComposeText(
      modifier = Modifier.align(Alignment.End).padding(4.dp),
      text = getString(R.string.gigglegrid_gifs_attribution),
      color = LocalChanTheme.current.textColorSecondaryCompose,
      fontSize = 11.ktu
    )
  }

  @Composable
  private fun ColumnScope.BuildGifs() {
    LazyVerticalGridWithFastScroller(
      modifier = Modifier.fillMaxWidth().weight(weight = 1f, fill = false),
      columns = GridCells.Adaptive(110.dp),
      draggableScrollbar = false
    ) {
      items(count = gifs.size, key = { index -> gifs[index].slug }) { index ->
        val gif = gifs[index]

        KurobaComposeImage(
          modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .kurobaClickable(
              bounded = true,
              onClick = {
                onGifSelected(gif)
                pop()
              }
            )
            .padding(2.dp),
          request = remember(gif.previewUrl) {
            ImageLoaderRequest(ImageLoaderRequestData.Url(httpUrl = gif.previewUrl, cacheFileType = CacheFileType.Other))
          },
          controllerKey = null,
          contentScale = ContentScale.Fit
        )
      }

      if (hasNext || isLoading || error != null) {
        item(span = { GridItemSpan(maxLineSpan) }) {
          KurobaComposeTextBarButton(
            enabled = !isLoading,
            text = error ?: getString(if (isLoading) R.string.loading else R.string.gigglegrid_load_more),
            onClick = { load(nextPage = page + 1, delayMs = 0L) }
          )
        }
      }
    }
  }

  companion object {
    private const val SEARCH_DELAY_MS = 500L
    private const val MAX_GIFS = 500
  }
}
