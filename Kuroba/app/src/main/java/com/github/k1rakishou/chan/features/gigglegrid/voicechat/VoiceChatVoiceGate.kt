package com.github.k1rakishou.chan.features.gigglegrid.voicechat

import kotlin.math.sqrt

/**
 * Doesn't let silence through, the site expects to only receive packets with a voice.
 * */
class VoiceChatVoiceGate {
  private var openFrames = 0

  fun isVoice(samples: ShortArray): Boolean {
    if (volumeOf(samples) >= VOICE_VOLUME) {
      openFrames = (OPEN_MS / VoiceChatCodec.FRAME_MS).toInt()
      return true
    }

    if (openFrames > 0) {
      openFrames--
      return true
    }

    return false
  }

  companion object {
    private const val VOICE_VOLUME = 0.02

    // Quiet ends of words
    private const val OPEN_MS = 280L

    internal fun volumeOf(samples: ShortArray): Double {
      return sqrt(samples.sumOf { sample -> (sample / 32768.0).let { value -> value * value } } / samples.size.coerceAtLeast(1))
    }
  }
}
