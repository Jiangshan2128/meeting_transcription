package com.example.meetingrecording.data.offline

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

  @Test
  fun ignoresChunksAfterData() {
    val samples = shortArrayOf(1000, -1000, 2000)
    val file = writeWav(samples, trailing = listChunk())
    try {
      WavPcmWindowSource(file).use { source ->
        assertEquals(samples.size.toLong(), source.sampleCount)
        val out = FloatArray(samples.size + 1) { 1f }
        source.read(0, out)
        assertArrayEquals(
          floatArrayOf(1000 / 32768f, -1000 / 32768f, 2000 / 32768f, 0f),
          out,
          0f,
        )
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun clampsDeclaredDataSizeToFileLength() {
    val samples = shortArrayOf(1, 2, 3)
    val file = writeWav(samples, declaredDataBytes = samples.size * 2 + 1000)
    try {
      WavPcmWindowSource(file).use { source ->
        assertEquals(samples.size.toLong(), source.sampleCount)
      }
    } finally {
      file.delete()
    }
  }

  @Test
  fun rejectsNon16kSampleRate() {
    val file = writeWav(shortArrayOf(1, 2, 3), sampleRate = 48_000)
    try {
      val failure = runCatching { WavPcmWindowSource(file).use {} }.exceptionOrNull()
      assertTrue(failure is IllegalStateException)
      assertTrue(failure?.message?.contains("sampleRate=48000") == true)
    } finally {
      file.delete()
    }
  }

  private fun listChunk(): ByteArray {
    val body = "INFOISFT".toByteArray(Charsets.US_ASCII)
    return ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("LIST".toByteArray(Charsets.US_ASCII))
      putInt(body.size)
      put(body)
    }.array()
  }

  private fun writeWav(
    samples: ShortArray,
    sampleRate: Int = 16_000,
    declaredDataBytes: Int = samples.size * 2,
    trailing: ByteArray = ByteArray(0),
  ): File {
    val actualDataBytes = samples.size * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + declaredDataBytes + trailing.size)
    header.put("WAVE".toByteArray())
    header.put("fmt ".toByteArray())
    header.putInt(16)
    header.putShort(1)
    header.putShort(1)
    header.putInt(sampleRate)
    header.putInt(sampleRate * 2)
    header.putShort(2)
    header.putShort(16)
    header.put("data".toByteArray())
    header.putInt(declaredDataBytes)
    val bytes = ByteBuffer.allocate(44 + actualDataBytes + trailing.size).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put(header.array())
    for (s in samples) bytes.putShort(s)
    bytes.put(trailing)
    val file = Files.createTempFile("wav-window", ".wav").toFile()
    file.writeBytes(bytes.array())
    return file
  }
}
