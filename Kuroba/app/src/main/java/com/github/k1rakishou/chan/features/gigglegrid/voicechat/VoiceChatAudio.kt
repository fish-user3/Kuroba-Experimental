package com.github.k1rakishou.chan.features.gigglegrid.voicechat

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Both functions work until they are cancelled.
 * */
object VoiceChatAudio {

  suspend fun play(mixer: VoiceChatMixer, isSoundOn: () -> Boolean) = withContext(Dispatchers.IO) {
    val minBufferSize = AudioTrack.getMinBufferSize(
      VoiceChatCodec.SAMPLE_RATE,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    if (minBufferSize <= 0) {
      throw IOException("Can't play the sound of the voice chat")
    }

    val track = AudioTrack(
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build(),
      AudioFormat.Builder()
        .setSampleRate(VoiceChatCodec.SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build(),
      minBufferSize.coerceAtLeast(VoiceChatCodec.FRAME_SAMPLES * 2 * 2),
      AudioTrack.MODE_STREAM,
      AudioManager.AUDIO_SESSION_ID_GENERATE
    )

    try {
      if (track.state != AudioTrack.STATE_INITIALIZED) {
        throw IOException("Can't play the sound of the voice chat")
      }

      track.play()

      while (isActive) {
        // Must be read even when it's not played to not become outdated
        val samples = mixer.next()
        if (!isSoundOn()) {
          samples.fill(0)
        }

        // Waits until the previous ones are played
        val written = track.write(samples, 0, samples.size)
        if (written < 0) {
          throw IOException("Can't play the sound of the voice chat ($written)")
        }
      }
    } finally {
      track.release()
    }
  }

  /**
   * RECORD_AUDIO permission must be already granted. The microphone is released when this function ends.
   *
   * @param onVoice is called for every frame with a voice
   * */
  @SuppressLint("MissingPermission")
  suspend fun capture(pushToTalk: Boolean, onVoice: (ShortArray) -> Unit) = withContext(Dispatchers.IO) {
    val minBufferSize = AudioRecord.getMinBufferSize(
      VoiceChatCodec.SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    if (minBufferSize <= 0) {
      throw IOException("The microphone is not supported")
    }

    val recorder = AudioRecord(
      // Removes the echo of the others
      MediaRecorder.AudioSource.VOICE_COMMUNICATION,
      VoiceChatCodec.SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      minBufferSize.coerceAtLeast(VoiceChatCodec.FRAME_SAMPLES * 2 * 4)
    )

    try {
      if (recorder.state != AudioRecord.STATE_INITIALIZED) {
        throw IOException("The microphone is not available")
      }

      recorder.startRecording()
      if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
        throw IOException("The microphone is used by another app")
      }

      val voiceGate = VoiceChatVoiceGate()
      val samples = ShortArray(VoiceChatCodec.FRAME_SAMPLES)
      var size = 0

      while (isActive) {
        val read = recorder.read(samples, size, samples.size - size)
        if (read < 0) {
          throw IOException("Failed to read from the microphone ($read)")
        }

        size += read
        if (size == samples.size) {
          size = 0
          if (isActive && (pushToTalk || voiceGate.isVoice(samples))) {
            onVoice(samples)
          }
        }
      }
    } finally {
      recorder.release()
    }
  }
}
