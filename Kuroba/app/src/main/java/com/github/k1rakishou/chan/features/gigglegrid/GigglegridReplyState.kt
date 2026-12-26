package com.github.k1rakishou.chan.features.gigglegrid

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.BaseGigglegridSite
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridBoardFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridFeatures
import com.github.k1rakishou.chan.core.site.sites.gigglegrid.GigglegridPostDraft
import com.github.k1rakishou.core_logger.Logger
import com.github.k1rakishou.model.data.descriptor.ChanDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * What the reply form has only on sites with the "Gigglegrid Next" engine.
 * */
@Stable
class GigglegridReplyState(
  private val site: BaseGigglegridSite,
  private val chanDescriptor: ChanDescriptor,
  private val coroutineScope: CoroutineScope
) {
  private val _draft = site.features.postDraft(chanDescriptor)
  private var loadJob: Job? = null

  val features: GigglegridFeatures
    get() = site.features
  val draft: StateFlow<GigglegridPostDraft>
    get() = _draft

  /**
   * null until the site has said what is enabled on the board
   * */
  var boardFeatures by mutableStateOf<GigglegridBoardFeatures?>(null)
    private set
  var flags by mutableStateOf<List<String>>(emptyList())
    private set

  fun load() {
    if (boardFeatures != null || loadJob?.isActive == true) {
      return
    }

    loadJob = coroutineScope.launch {
      try {
        val currentFlags = site.settings.flags(chanDescriptor.boardCode())
        flags = currentFlags.value
        boardFeatures = features.boardFeatures(chanDescriptor.boardCode())
        currentFlags.collect { newFlags -> flags = newFlags }
      } catch (error: IOException) {
        Logger.error(TAG) { "Failed to load features of $chanDescriptor: ${error.message}" }
      }
    }
  }

  fun updateDraft(updater: (GigglegridPostDraft) -> GigglegridPostDraft) {
    _draft.update(updater)
  }

  fun updateFlags(newFlags: List<String>) {
    flags = newFlags
    coroutineScope.launch { site.settings.saveFlags(chanDescriptor.boardCode(), newFlags) }
  }

  fun isActive(button: Button, draft: GigglegridPostDraft): Boolean {
    return when (button) {
      Button.Poll -> draft.poll != null
      Button.VoiceChat -> draft.voiceChat != null
      Button.Game -> draft.game != null
      Button.Flags -> flags.isNotEmpty()
      Button.Emotes,
      Button.Gif,
      Button.Oekaki,
      Button.Voice -> false
    }
  }

  enum class Button(@StringRes val nameId: Int) {
    Emotes(R.string.gigglegrid_emotes),
    Gif(R.string.gigglegrid_gif),
    Oekaki(R.string.gigglegrid_oekaki),
    Voice(R.string.gigglegrid_voice),
    Poll(R.string.gigglegrid_poll),
    VoiceChat(R.string.gigglegrid_voice_chat),
    Game(R.string.gigglegrid_game),
    Flags(R.string.gigglegrid_flags)
  }

  companion object {
    private const val TAG = "GigglegridReplyState"

    fun buttons(features: GigglegridBoardFeatures, isNewThread: Boolean): List<Button> {
      return Button.entries.filter { button ->
        when (button) {
          Button.Emotes -> true
          Button.Gif -> features.gifs && features.maxFiles > 0
          Button.Oekaki,
          Button.Voice -> features.maxFiles > 0
          Button.Poll -> features.polls && (isNewThread || !features.pollsOpOnly)
          // The app has no accounts on this site
          Button.VoiceChat -> features.voiceChat && !features.voiceChatNeedsAccount
          Button.Game -> features.games && !features.gamesNeedAccount
          Button.Flags -> features.hasFlagsToPick
        }
      }
    }
  }
}
