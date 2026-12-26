package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.cache.CacheFileType
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridBoardFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridCatalogItem
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.kurobaClickable
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequest
import com.github.k1rakishou.chan.ui.compose.image.ImageLoaderRequestData
import com.github.k1rakishou.chan.ui.compose.image.KurobaComposeImage
import com.github.k1rakishou.chan.ui.compose.lazylist.LazyColumnWithFastScroller
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.common.errorMessageOrClassName

class GigglegridFlagPickerController(
  context: Context,
  private val features: GigglegridBoardFeatures,
  selectedFlags: List<String>,
  private val loadFlags: suspend () -> List<GigglegridCatalogItem>,
  private val onSelectionChanged: (List<String>) -> Unit
) : GigglegridDialogController(context) {
  private var flags by mutableStateOf<List<GigglegridCatalogItem>>(emptyList())
  private var selected by mutableStateOf(selectedFlags)
  private var error by mutableStateOf<String?>(null)
  private var isLoading by mutableStateOf(false)
  private var query by mutableStateOf("")

  override val title: String
    get() = getString(R.string.gigglegrid_flags_title, selected.size, features.maxFlags)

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
      val ownFlags = if (features.geoFlag) {
        listOf(
          GigglegridCatalogItem(OWN_COUNTRY_SLUG, getString(R.string.gigglegrid_flags_own_country), null),
          GigglegridCatalogItem(OWN_STATE_SLUG, getString(R.string.gigglegrid_flags_own_state), null)
        )
      } else {
        emptyList()
      }

      flags = (ownFlags + loadFlags()).distinctBy { flag -> flag.slug }
      isLoading = false
    }
  }

  private fun add(slug: String) {
    val newSelection = GigglegridCatalogItem.addFlag(selected, slug, features.maxFlags)
    if (newSelection == null) {
      showErrorToast(getString(R.string.gigglegrid_flags_too_many, features.maxFlags))
      return
    }

    select(newSelection)
  }

  private fun select(newSelection: List<String>) {
    selected = newSelection
    onSelectionChanged(newSelection)
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    GigglegridTextField(value = query, label = getString(R.string.search_hint), onValueChange = { query = it })

    BuildSelectedFlags()

    val foundFlags = remember(flags, query) { flags.filter { flag -> flag.matches(query) } }
    if (foundFlags.isEmpty()) {
      GigglegridListStatus(
        modifier = Modifier.fillMaxWidth().height(200.dp),
        error = error,
        isLoading = isLoading,
        onRetry = { load() }
      )
    } else {
      LazyColumnWithFastScroller(
        modifier = Modifier.fillMaxWidth().weight(weight = 1f, fill = false),
        state = rememberLazyListState(),
        draggableScrollbar = false
      ) {
        items(count = foundFlags.size, key = { index -> foundFlags[index].slug }) { index ->
          BuildFlag(foundFlags[index])
        }
      }
    }
  }

  @Composable
  private fun BuildSelectedFlags() {
    if (selected.isEmpty()) {
      return
    }

    FlowRow(
      modifier = Modifier.fillMaxWidth().heightIn(max = 140.dp).verticalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(2.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      selected.forEachIndexed { index, slug ->
        GigglegridChip(
          text = flags.firstOrNull { flag -> flag.slug == slug }?.label ?: slug,
          selected = true,
          onRemove = { select(selected.filterIndexed { otherIndex, _ -> otherIndex != index }) },
          onClick = { select(selected.filterIndexed { otherIndex, _ -> otherIndex != index }) }
        )
      }

      GigglegridChip(text = getString(R.string.clear), onClick = { select(emptyList()) })
    }
  }

  @Composable
  private fun BuildFlag(flag: GigglegridCatalogItem) {
    val isSelected = flag.slug in selected

    Row(
      modifier = Modifier
        .fillMaxWidth()
        .kurobaClickable(bounded = true, onClick = { add(flag.slug) })
        .padding(horizontal = 8.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically
    ) {
      if (flag.imageUrl != null) {
        KurobaComposeImage(
          modifier = Modifier.size(width = 32.dp, height = 24.dp),
          request = remember(flag.imageUrl) {
            ImageLoaderRequest(ImageLoaderRequestData.Url(httpUrl = flag.imageUrl, cacheFileType = CacheFileType.Other))
          },
          controllerKey = null,
          contentScale = ContentScale.Fit
        )
      } else {
        Spacer(modifier = Modifier.width(32.dp))
      }

      Spacer(modifier = Modifier.width(8.dp))

      KurobaComposeText(
        modifier = Modifier.weight(1f),
        text = flag.label,
        color = if (isSelected) LocalChanTheme.current.accentColorCompose else null,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }

  companion object {
    // The site figures them out by itself
    private const val OWN_COUNTRY_SLUG = "country"
    private const val OWN_STATE_SLUG = "state"
  }
}
