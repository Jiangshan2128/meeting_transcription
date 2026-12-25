package com.example.meetingrecording.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16 kHz mono 16-bit WAV 的按块读写，不把整段音频读进内存。 */
internal object WavPcmIo {
  fun write(
    file: File,
    sampleCount: Long,
    sampleRate: Int = 16_000,
    readChunk: (startSample: Long, dst: FloatArray) -> Unit,
  ) {
    file.parentFile?.mkdirs()
    val dataBytes = sampleCount * 2
    WavPcmRecorder.writeWavHeader(file, sampleRate, dataBytes = 0)
    val buf = FloatArray(CHUNK_SAMPLES)
    val bytes = ByteArray(CHUNK_SAMPLES * 2)
    RandomAccessFile(file, "rw").use { raf ->
      raf.seek(44)
      var offset = 0L
      while (offset < sampleCount) {
        val n = minOf(CHUNK_SAMPLES.toLong(), sampleCount - offset).toInt()
        readChunk(offset, buf)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until n) {
          val clipped = buf[i].coerceIn(-1f, 1f)
          val pcm = (clipped * 32767f).toInt().coerceIn(-32768, 32767)
          bb.putShort(pcm.toShort())
        }
        raf.write(bytes, 0, n * 2)
        offset += n
      }
    }
    WavPcmRecorder.writeWavHeader(file, sampleRate, dataBytes)
  }

  private const val CHUNK_SAMPLES = 4096
}
