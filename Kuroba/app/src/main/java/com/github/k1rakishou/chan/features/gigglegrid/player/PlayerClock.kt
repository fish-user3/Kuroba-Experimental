package com.github.k1rakishou.chan.features.gigglegrid.player

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The time of the site. The clocks of phones are wrong too often to be used to watch something together.
 * */
class PlayerClock(private val currentTime: () -> Long) {
  private var offset: Double? = null

  fun now(): Long = currentTime() + (offset ?: 0.0).roundToLong()

  /**
   * @param requestedAt and [receivedAt] are when the request with [serverNow] was sent and when it ended
   * */
  fun onServerTime(serverNow: Long, requestedAt: Long, receivedAt: Long) {
    val newOffset = serverNow - (requestedAt + receivedAt) / 2.0
    val oldOffset = offset

    offset = if (oldOffset == null || abs(newOffset - oldOffset) > MAX_DIFFERENCE_MS) {
      newOffset
    } else {
      oldOffset * (1 - NEW_OFFSET_WEIGHT) + newOffset * NEW_OFFSET_WEIGHT
    }
  }

  companion object {
    private const val MAX_DIFFERENCE_MS = 1500
    private const val NEW_OFFSET_WEIGHT = 0.35
  }
}
