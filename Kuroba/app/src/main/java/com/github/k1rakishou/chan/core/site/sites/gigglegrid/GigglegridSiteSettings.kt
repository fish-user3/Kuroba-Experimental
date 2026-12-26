package com.github.k1rakishou.chan.core.site.sites.gigglegrid

import com.github.k1rakishou.chan.core.site.SiteDependencies
import com.github.k1rakishou.chan.core.site.settings.SiteSpecificSettings
import com.github.k1rakishou.model.data.descriptor.SiteDescriptor
import com.github.k1rakishou.v2.KurobaInitialSettingsState
import com.github.k1rakishou.v2.KurobaSettingInfo
import com.github.k1rakishou.v2.KurobaSettingKey
import com.github.k1rakishou.v2.settings.KurobaMapSetting
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

class GigglegridSiteSettings(
  siteDescriptor: SiteDescriptor,
  dependencies: SiteDependencies
) : SiteSpecificSettings, KurobaSettingInfo {
  // The pass is short-lived and bound to the ip address
  override val backupable: Boolean = false
  override val initialSettingsState: KurobaInitialSettingsState = dependencies.kurobaSettings.initialSettingsState

  /**
   * Host -> cookies. Stored per host so that the cookies are never sent anywhere else when the user changes the domain.
   * */
  val postingCookies by lazy {
    KurobaMapSetting<String, String>(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      moshi = dependencies.moshi,
      mapperTo = { keyValue -> KurobaMapSetting.MapSettingEntry(keyValue.key, keyValue.value) },
      mapperFrom = { entry -> KurobaMapSetting.KeyValue(entry.key, entry.value) },
      key = KurobaSettingKey.Site.Gigglegrid.PostingCookies(siteDescriptor.siteName),
      default = emptyMap()
    )
  }

  /**
   * Board code -> flags the user has picked, separated with spaces.
   * */
  private val lastUsedFlags by lazy {
    KurobaMapSetting<String, String>(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      moshi = dependencies.moshi,
      mapperTo = { keyValue -> KurobaMapSetting.MapSettingEntry(keyValue.key, keyValue.value) },
      mapperFrom = { entry -> KurobaMapSetting.KeyValue(entry.key, entry.value) },
      key = KurobaSettingKey.Site.Gigglegrid.LastUsedFlags(siteDescriptor.siteName),
      default = emptyMap()
    )
  }

  /**
   * Board code -> posts the user has voted for, see [GigglegridOwnVotes]
   * */
  val ownVotes by lazy {
    KurobaMapSetting<String, String>(
      database = dependencies.settingsDatabase,
      kurobaSettingInfo = this,
      moshi = dependencies.moshi,
      mapperTo = { keyValue -> KurobaMapSetting.MapSettingEntry(keyValue.key, keyValue.value) },
      mapperFrom = { entry -> KurobaMapSetting.KeyValue(entry.key, entry.value) },
      key = KurobaSettingKey.Site.Gigglegrid.OwnVotes(siteDescriptor.siteName),
      default = emptyMap()
    )
  }

  // All reply forms of the board must show the flags that are going to be sent
  private val flagFlows = ConcurrentHashMap<String, MutableStateFlow<List<String>>>()

  suspend fun flags(boardCode: String): StateFlow<List<String>> {
    return flagFlows[boardCode]
      ?: loadFlags(boardCode).let { flags -> flagFlows.getOrPut(boardCode) { MutableStateFlow(flags) } }
  }

  private suspend fun loadFlags(boardCode: String): List<String> {
    return lastUsedFlags.get(boardCode).orEmpty().split(' ').filter { slug -> slug.isNotEmpty() }
  }

  suspend fun saveFlags(boardCode: String, flags: List<String>) {
    flagFlows.getOrPut(boardCode) { MutableStateFlow(flags) }.value = flags
    lastUsedFlags.put(boardCode, flags.joinToString(separator = " "))
  }
}
