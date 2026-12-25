package com.github.k1rakishou.chan.core.site.sites.gigglegrid

/**
 * boymoder.win and chud.win are the same site (same boards, threads and post numbers) on two domains.
 */
class Boymoder : BaseGigglegridSite(
  defaultDomain = "https://boymoder.win"
) {
  override val name: String = SITE_NAME

  companion object {
    const val SITE_NAME = "Boymoder.win"
  }
}
