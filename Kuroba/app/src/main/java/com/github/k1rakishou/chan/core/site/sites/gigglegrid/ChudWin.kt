package com.github.k1rakishou.chan.core.site.sites.gigglegrid

/**
 * boymoder.win and chud.win are the same site (same boards, threads and post numbers) on two domains.
 */
class ChudWin : BaseGigglegridSite(
  defaultDomain = "https://chud.win"
) {
  override val name: String = SITE_NAME

  companion object {
    const val SITE_NAME = "Chud.win"
  }
}
