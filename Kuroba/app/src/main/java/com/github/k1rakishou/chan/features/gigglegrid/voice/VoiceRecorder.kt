package com.github.k1rakishou.chan.features.gigglegrid.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Records 16 bit mono wav files, the same ones the recorder of the site makes.
 * */
class VoiceRecorder {
  @Volatile
  private var stopped = false

  fun stop() {
    stopped = true
  }

  /**
   * Records until [stop] is called or [maxSeconds] have passed. RECORD_AUDIO permission must be already granted.
   *
   * @param onProgress is called with the length of the recording and the current volume (0..1)
   * */
  @SuppressLint("MissingPermission")
  suspend fun record(outputFile: File, maxSeconds: Int, onProgress: (millis: Long, volume: Float) -> Unit) {
    withContext(Dispatchers.IO) {
      val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
      if (minBufferSize <= 0) {
        throw IOException("The microphone is not supported")
      }

      val recorder = AudioRecord(
        MediaRecorder.AudioSource.MIC,
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        minBufferSize * 4
      )

      try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
          throw IOException("The microphone is not available")
        }

        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
          throw IOException("The microphone is used by another app")
        }

        RandomAccessFile(outputFile, "rw").use { file ->
          file.setLength(0)
          file.write(wavHeader(0))

          val dataSize = writeSamples(recorder, file, maxSeconds, onProgress) { ensureActive() }

          file.seek(0)
          file.write(wavHeader(dataSize))
        }
      } finally {
        recorder.release()
      }
    }
  }

  private fun writeSamples(
    recorder: AudioRecord,
    file: RandomAccessFile,
    maxSeconds: Int,
    onProgress: (Long, Float) -> Unit,
    ensureActive: () -> Unit
  ): Int {
    val maxDataSize = maxSeconds * BYTES_PER_SECOND
    val buffer = ByteArray(BYTES_PER_SECOND / 10)
    var dataSize = 0

    while (!stopped && dataSize < maxDataSize) {
      ensureActive()

      val read = recorder.read(buffer, 0, buffer.size.coerceAtMost(maxDataSize - dataSize))
      if (read < 0) {
        throw IOException("Failed to read from the microphone ($read)")
      }

      file.write(buffer, 0, read)
      dataSize += read
      onProgress(dataSize * 1000L / BYTES_PER_SECOND, volumeOf(buffer, read))
    }

    return dataSize
  }

  companion object {
    const val SAMPLE_RATE = 24_000
    private const val BYTES_PER_SECOND = SAMPLE_RATE * 2
    private const val MAX_SECONDS = 120
    private const val MIN_SECONDS = 5

    /**
     * Same as on the site: up to two minutes but the file must not be bigger than what the board allows.
     * */
    fun maxSeconds(maxFileBytes: Long): Int {
      return (maxFileBytes * 9 / 10 / BYTES_PER_SECOND).coerceIn(MIN_SECONDS.toLong(), MAX_SECONDS.toLong()).toInt()
    }

    internal fun volumeOf(buffer: ByteArray, size: Int): Float {
      var max = 0
      for (index in 0 until size - 1 step 2) {
        val sample = (buffer[index].toInt() and 0xFF) or (buffer[index + 1].toInt() shl 8)
        max = maxOf(max, abs(sample))
      }

      return (max / 32768f).coerceIn(0f, 1f)
    }

    internal fun wavHeader(dataSize: Int): ByteArray {
      return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray(Charsets.US_ASCII))
        .putInt(36 + dataSize)
        .put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        .putInt(16)
        .putShort(1)
        .putShort(1)
        .putInt(SAMPLE_RATE)
        .putInt(BYTES_PER_SECOND)
        .putShort(2)
        .putShort(16)
        .put("data".toByteArray(Charsets.US_ASCII))
        .putInt(dataSize)
        .array()
    }
  }
}
