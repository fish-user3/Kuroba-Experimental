package com.github.k1rakishou.chan.features.gigglegrid

import android.content.Context
import java.io.File

/**
 * Recordings and drawings that were not attached to a post yet. Only one of them can exist at a time. The site sees
 * the names, so they must not have the local time in them.
 * */
internal object GigglegridFiles {
  private const val DIR_NAME = "gigglegrid_attachments"

  fun newVoiceFile(context: Context): File {
    return newFile(context, "voice.wav")
  }

  fun newDrawingFile(context: Context, animated: Boolean): File {
    return newFile(context, "oekaki.${if (animated) "gif" else "png"}")
  }

  /**
   * The app could have been killed the last time
   * */
  fun deleteOldFiles(context: Context) {
    File(context.cacheDir, DIR_NAME).deleteRecursively()
  }

  private fun newFile(context: Context, name: String): File {
    val dir = File(context.cacheDir, DIR_NAME)
    dir.deleteRecursively()
    dir.mkdirs()

    return File(dir, name)
  }
}
