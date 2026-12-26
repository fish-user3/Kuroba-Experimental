package com.github.k1rakishou.chan.features.gigglegrid.voicechat

/**
 * IMA ADPCM and the packets it's sent in. Every frame is 20 ms of 16 bit mono sound.
 * */
object VoiceChatCodec {
  const val SAMPLE_RATE = 24_000
  const val FRAME_SAMPLES = 480
  const val FRAME_MS = 20L

  // First sample, step index, padding
  private const val FRAME_HEADER_SIZE = 4
  private const val FRAME_SIZE = FRAME_HEADER_SIZE + FRAME_SAMPLES / 2

  // Version, sequence number, flags
  private const val OUTGOING_HEADER_SIZE = 4

  // Version, slot, sequence number, flags
  private const val INCOMING_HEADER_SIZE = 6
  private const val VERSION: Byte = 1

  private val INDEX_CHANGES = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
  private val STEPS = intArrayOf(
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130,
    143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282,
    1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
    9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
  )

  /**
   * Keeps the step index between the frames, so there must be one for every connection.
   * */
  class Encoder {
    private var stepIndex = 0
    private var sequence = 0

    /**
     * @param samples exactly [FRAME_SAMPLES] of them
     * @return a packet for the site
     * */
    fun encode(samples: ShortArray): ByteArray {
      require(samples.size == FRAME_SAMPLES) { "Bad frame size: ${samples.size}" }

      val packet = ByteArray(OUTGOING_HEADER_SIZE + FRAME_SIZE)
      packet[0] = VERSION
      packet[1] = sequence.toByte()
      packet[2] = (sequence shr 8).toByte()
      sequence = (sequence + 1) and 0xFFFF

      var predicted = samples[0].toInt()
      packet[OUTGOING_HEADER_SIZE] = predicted.toByte()
      packet[OUTGOING_HEADER_SIZE + 1] = (predicted shr 8).toByte()
      packet[OUTGOING_HEADER_SIZE + 2] = stepIndex.toByte()

      samples.forEachIndexed { index, sample ->
        val step = STEPS[stepIndex]
        var difference = sample - predicted
        var code = 0
        if (difference < 0) {
          code = 8
          difference = -difference
        }
        if (difference >= step) {
          code = code or 4
          difference -= step
        }
        if (difference >= step shr 1) {
          code = code or 2
          difference -= step shr 1
        }
        if (difference >= step shr 2) {
          code = code or 1
        }

        predicted = nextSample(predicted, step, code)
        stepIndex = nextStepIndex(stepIndex, code)

        val position = OUTGOING_HEADER_SIZE + FRAME_HEADER_SIZE + index / 2
        val shift = if (index % 2 == 0) 0 else 4
        packet[position] = (packet[position].toInt() or (code shl shift)).toByte()
      }

      return packet
    }
  }

  /**
   * [slot] is the number of the one who speaks
   * */
  class IncomingFrame(val slot: Int, val samples: ShortArray)

  fun decode(packet: ByteArray): IncomingFrame? {
    if (packet.size != INCOMING_HEADER_SIZE + FRAME_SIZE || packet[0] != VERSION) {
      return null
    }

    fun byte(index: Int): Int = packet[index].toInt() and 0xFF

    var predicted = byte(INCOMING_HEADER_SIZE) or (packet[INCOMING_HEADER_SIZE + 1].toInt() shl 8)
    var stepIndex = byte(INCOMING_HEADER_SIZE + 2).coerceAtMost(STEPS.lastIndex)

    val samples = ShortArray(FRAME_SAMPLES) { index ->
      val codes = byte(INCOMING_HEADER_SIZE + FRAME_HEADER_SIZE + index / 2)
      val code = if (index % 2 == 0) codes and 0xF else codes shr 4

      predicted = nextSample(predicted, STEPS[stepIndex], code)
      stepIndex = nextStepIndex(stepIndex, code)
      return@ShortArray predicted.toShort()
    }

    return IncomingFrame(slot = byte(1) or (byte(2) shl 8), samples = samples)
  }

  private fun nextSample(predicted: Int, step: Int, code: Int): Int {
    var difference = step shr 3
    if (code and 4 != 0) {
      difference += step
    }
    if (code and 2 != 0) {
      difference += step shr 1
    }
    if (code and 1 != 0) {
      difference += step shr 2
    }

    val next = if (code and 8 != 0) predicted - difference else predicted + difference
    return next.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
  }

  private fun nextStepIndex(stepIndex: Int, code: Int): Int {
    return (stepIndex + INDEX_CHANGES[code and 7]).coerceIn(0, STEPS.lastIndex)
  }
}
