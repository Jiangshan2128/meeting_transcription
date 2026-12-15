package com.example.meetingrecording.data.offline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class WavPcmWindowSourceTest {
  @Test
  fun readsWindowAndZeroPadsPastTheEnds() {
    val file = writeWav(shortArrayOf(0, 16_384, -32_768, 32_767, 1))
    try {
      WavPcmWindowSource(file).use { source ->
        assertEquals(5L, source.sampleCount)
        val first = FloatArray(3)
        source.read(0, first)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f), first, 0f)
        val tail = FloatArray(4)
        source.read(3, tail)
        assertArrayEquals(floatArrayOf(32_767 / 32768f, 1 / 32768f, 0f, 0f), tail, 0f)
        val past = FloatArray(2) { 1f }
        source.read(100, past)
        assertArrayEquals(floatArrayOf(0f, 0f), past, 0f)
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun readsAcrossInternalChunkBoundary() {
    val samples = ShortArray(10_000) { (it % 20_000 - 10_000).toShort() }
    val file = writeWav(samples)
    try {
      WavPcmWindowSource(file).use { source ->
        val out = FloatArray(samples.size)
        source.read(0, out)
        for (i in samples.indices) assertEquals(samples[i] / 32768f, out[i], 0f)
      }
    } finally {
      file.delete()
    }
  }

  private fun writeWav(samples: ShortArray): File {
    val dataBytes = samples.size * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + dataBytes)
    header.put("WAVE".toByteArray())
    header.put("fmt ".toByteArray())
    header.putInt(16)
    header.putShort(1)
    header.putShort(1)
    header.putInt(16_000)
    header.putInt(16_000 * 2)
    header.putShort(2)
    header.putShort(16)
    header.put("data".toByteArray())
    header.putInt(dataBytes)
    val bytes = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put(header.array())
    for (s in samples) bytes.putShort(s)
    val file = Files.createTempFile("wav-window", ".wav").toFile()
    file.writeBytes(bytes.array())
    return file
  }
}
