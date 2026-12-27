package com.github.k1rakishou.chan.core.site.common.vichan

import com.github.k1rakishou.chan.ui.captcha.flow.SitePostPage
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * What the post form of the site has besides the usual fields and files.
 *
 * @param withPoll the poll is filled in on the page of the site
 * @param threadOptions names of the checkboxes, only for new threads
 * */
data class VichanPostDraft(
  val embedUrl: String = "",
  val withPoll: Boolean = false,
  val threadOptions: Set<String> = emptySet()
) {
  // The site only shows those parts of the form after they were clicked
  val formActions: List<String>
    get() = listOfNotNull(
      "upload-embed".takeIf { embedUrl.isNotEmpty() },
      SitePostPage.POLL_ACTION.takeIf { withPoll }
    )

  companion object {
    const val MAX_EMBED_URL_LENGTH = 120

    fun parseEmbedUrl(text: String): String? {
      val trimmed = text.trim()
      return trimmed.takeIf { it.length <= MAX_EMBED_URL_LENGTH && it.toHttpUrlOrNull() != null }
    }
  }
}

class VichanPostDrafts {
  private val drafts = ConcurrentHashMap<ChanDescriptor, MutableStateFlow<VichanPostDraft>>()

  fun get(chanDescriptor: ChanDescriptor): MutableStateFlow<VichanPostDraft> {
    return drafts.getOrPut(chanDescriptor) { MutableStateFlow(VichanPostDraft()) }
  }

  fun onPosted(chanDescriptor: ChanDescriptor) {
    drafts[chanDescriptor]?.value = VichanPostDraft()
  }
}
