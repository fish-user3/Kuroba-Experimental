package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Recordings and drawings that were not attached to a post yet. Only one of them can exist at a time.
 * */
internal object GigglegridFiles {
  private const val DIR_NAME = "gigglegrid_attachments"

  fun newVoiceFile(context: Context, now: Long = System.currentTimeMillis()): File {
    val time = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
    return newFile(context, "voice-$time.wav")
  }

  fun newDrawingFile(context: Context, animated: Boolean, now: Long = System.currentTimeMillis()): File {
    return newFile(context, "oekaki-$now.${if (animated) "gif" else "png"}")
  }

  private fun newFile(context: Context, name: String): File {
    val dir = File(context.cacheDir, DIR_NAME)
    // The app could have been killed the last time
    dir.deleteRecursively()
    dir.mkdirs()

    return File(dir, name)
  }
}
