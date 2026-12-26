package com.github.k1rakishou.chan.features.gigglegrid.voicechat

/**
 * Mixes the voices of everybody into one. The frames come from the network at random moments, so a bit of them is always
 * kept in the queue.
 * */
class VoiceChatMixer {
  private val voices = HashMap<Int, Voice>()

  @Synchronized
  fun add(frame: VoiceChatCodec.IncomingFrame) {
    if (frame.slot !in voices && voices.size >= MAX_VOICES) {
      return
    }

    val voice = voices.getOrPut(frame.slot) { Voice() }
    voice.queue.addLast(frame.samples)

    if (voice.queue.size > MAX_QUEUE_SIZE) {
      // Better to lose some of it than to hear it too late
      while (voice.queue.size > START_QUEUE_SIZE) {
        voice.queue.removeFirst()
      }
    }
  }

  /**
   * @return the next [VoiceChatCodec.FRAME_SAMPLES] samples, silence if nobody speaks
   * */
  @Synchronized
  fun next(): ShortArray {
    val sums = IntArray(VoiceChatCodec.FRAME_SAMPLES)

    voices.values.removeAll { voice ->
      if (!voice.isPlaying && voice.queue.size < START_QUEUE_SIZE) {
        // The rest of a short sound must be heard too
        voice.framesWaited++
        if (voice.queue.isEmpty()) {
          return@removeAll voice.framesWaited > MAX_FRAMES_WAITED
        }
        if (voice.framesWaited <= START_QUEUE_SIZE) {
          return@removeAll false
        }
      }

      voice.isPlaying = true
      voice.framesWaited = 0
      voice.queue.removeFirstOrNull()?.forEachIndexed { index, sample -> sums[index] += sample.toInt() }
      if (voice.queue.isEmpty()) {
        voice.isPlaying = false
      }
      return@removeAll false
    }

    return ShortArray(sums.size) { index -> sums[index].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() }
  }

  private class Voice {
    val queue = ArrayDeque<ShortArray>()
    var isPlaying = false
    var framesWaited = 0
  }

  companion object {
    private const val MAX_VOICES = 64
    private const val START_QUEUE_SIZE = 2
    private const val MAX_QUEUE_SIZE = 14
    private const val MAX_FRAMES_WAITED = 500
  }
}
