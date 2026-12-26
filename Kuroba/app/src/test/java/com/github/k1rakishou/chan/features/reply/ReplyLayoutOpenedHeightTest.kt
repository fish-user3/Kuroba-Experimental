package com.github.k1rakishou.chan.features.reply

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyLayoutOpenedHeightTest {

  @Test
  fun `there is no empty space under the content`() {
    assertEquals(300, height(contentHeight = 300))
  }

  @Test
  fun `is never lower than the buttons on the right need or higher than allowed`() {
    assertEquals(190, height(contentHeight = 100))
    assertEquals(400, height(contentHeight = 900))
  }

  @Test
  fun `uses the maximum while the content was not measured yet`() {
    assertEquals(400, height(contentHeight = 0))
  }

  @Test
  fun `small screens`() {
    assertEquals(320, height(contentHeight = 900, availableHeight = 320))
    assertEquals(270, height(contentHeight = 900, availableHeight = 100))
  }

  private fun height(contentHeight: Int, availableHeight: Int = 1000): Int {
    return openedHeight(
      defaultHeight = 270,
      buttonsHeight = 130,
      minHeight = 190,
      contentHeight = contentHeight,
      availableHeight = availableHeight
    )
  }
}
