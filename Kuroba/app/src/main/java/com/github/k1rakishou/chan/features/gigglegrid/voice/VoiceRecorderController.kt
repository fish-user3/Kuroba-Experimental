package com.github.k1rakishou.chan.features.gigglegrid.voice

import android.content.Context
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.github.k1rakishou.chan.R
import com.github.k1rakishou.chan.core.manager.ApplicationVisibilityListener
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridDialogController
import com.github.k1rakishou.chan.features.gigglegrid.GigglegridFiles
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeText
import com.github.k1rakishou.chan.ui.compose.components.KurobaComposeTextBarButton
import com.github.k1rakishou.chan.ui.compose.ktu
import com.github.k1rakishou.chan.ui.compose.providers.LocalChanTheme
import com.github.k1rakishou.chan.utils.AppModuleAndroidUtils.getString
import com.github.k1rakishou.core_logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.File

/**
 * The microphone is only used between "record" and "stop". Closing the window deletes the recording.
 * */
class VoiceRecorderController(
  context: Context,
  maxFileBytes: Long,
  private val onRecorded: (File) -> Unit
) : GigglegridDialogController(context) {
  private val maxSeconds = VoiceRecorder.maxSeconds(maxFileBytes)

  private var state by mutableStateOf(State.Idle)
  private var millis by mutableStateOf(0L)
  private var volume by mutableStateOf(0f)

  private var recorder: VoiceRecorder? = null
  private var recordJob: Job? = null
  private var player: MediaPlayer? = null
  private var file: File? = null

  override val title: String = getString(R.string.gigglegrid_voice)
  override val closableByClickingOutside = mutableStateOf(false)

  // Don't keep recording when the user can't see it
  private val visibilityListener = ApplicationVisibilityListener { visibility ->
    if (visibility.isInBackground()) {
      recorder?.stop()
      stopPlaying()
    }
  }

  override fun onCreate() {
    super.onCreate()
    applicationVisibilityManager.addListener(visibilityListener)
  }

  override fun onDestroy() {
    super.onDestroy()
    applicationVisibilityManager.removeListener(visibilityListener)
    stopPlaying()
    recorder?.stop()

    val fileToDelete = file
    val job = recordJob
    if (job != null && job.isActive) {
      job.invokeOnCompletion { fileToDelete?.delete() }
    } else {
      fileToDelete?.delete()
    }
  }

  private fun record() {
    if (state == State.Recording) {
      return
    }

    stopPlaying()

    recordJob = launchCatching(onError = { error ->
      state = State.Idle
      showError(error)
    }) {
      if (!requestMicrophonePermission()) {
        return@launchCatching
      }

      val newFile = GigglegridFiles.newVoiceFile(context.applicationContext)
      val newRecorder = VoiceRecorder()
      file = newFile
      recorder = newRecorder
      millis = 0L
      state = State.Recording

      try {
        newRecorder.record(newFile, maxSeconds) { newMillis, newVolume ->
          millis = newMillis
          volume = newVolume
        }
      } catch (error: CancellationException) {
        newFile.delete()
        throw error
      } finally {
        recorder = null
        volume = 0f
      }

      state = if (millis > 0L) State.Recorded else State.Idle
    }
  }

  private fun play() {
    val recordedFile = file
      ?: return

    try {
      player = MediaPlayer().apply {
        setDataSource(recordedFile.absolutePath)
        setOnCompletionListener { stopPlaying() }
        prepare()
        start()
      }
      state = State.Playing
    } catch (error: Exception) {
      Logger.error(TAG, error) { "Failed to play the recording" }
      stopPlaying()
      showError(error)
    }
  }

  private fun stopPlaying() {
    player?.release()
    player = null

    if (state == State.Playing) {
      state = State.Recorded
    }
  }

  private fun attach() {
    val recordedFile = file
      ?: return

    // Is deleted by whoever has received it
    file = null
    onRecorded(recordedFile)
    pop()
  }

  @Composable
  override fun ColumnScope.BuildDialogContent() {
    val chanTheme = LocalChanTheme.current

    KurobaComposeText(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      text = "${formatTime(millis / 1000)} / ${formatTime(maxSeconds.toLong())}",
      color = if (state == State.Recording) chanTheme.accentColorCompose else null,
      fontSize = 28.ktu,
      textAlign = TextAlign.Center
    )

    Box(modifier = Modifier.fillMaxWidth().height(6.dp).background(chanTheme.backColorSecondaryCompose)) {
      Box(modifier = Modifier.fillMaxWidth(volume).height(6.dp).background(chanTheme.accentColorCompose))
    }

    KurobaComposeText(
      modifier = Modifier.fillMaxWidth().padding(8.dp),
      text = getString(if (state == State.Recording) R.string.gigglegrid_voice_recording else R.string.gigglegrid_voice_description),
      color = chanTheme.textColorSecondaryCompose,
      fontSize = 12.ktu,
      textAlign = TextAlign.Center
    )

    Row(modifier = Modifier.align(Alignment.End)) {
      KurobaComposeTextBarButton(text = getString(R.string.cancel), onClick = { pop() })

      when (state) {
        State.Idle -> {
          KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_voice_record), onClick = { record() })
        }
        State.Recording -> {
          KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_stop), onClick = { recorder?.stop() })
        }
        State.Recorded,
        State.Playing -> {
          KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_voice_record_again), onClick = { record() })

          if (state == State.Playing) {
            KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_stop), onClick = { stopPlaying() })
          } else {
            KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_voice_play), onClick = { play() })
          }

          KurobaComposeTextBarButton(text = getString(R.string.gigglegrid_attach), onClick = { attach() })
        }
      }
    }
  }

  private fun formatTime(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)

  private enum class State {
    Idle,
    Recording,
    Recorded,
    Playing
  }

  companion object {
    private const val TAG = "VoiceRecorderController"
  }
}
