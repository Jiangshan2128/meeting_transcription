package com.example.meetingrecording.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class MeetingAudioPreprocessorTest {
  @Test
  fun longSilenceBetweenSpeechIsRemoved() {
    val input = writeWav(concat(sine(0.04f, 0.5), silence(2.0), sine(0.04f, 0.5)))
    val output = Files.createTempFile("prep-long", ".wav").toFile()
    try {
      val originalBytes = input.readBytes()
      val result = MeetingAudioPreprocessor.prepare(input, output)
      assertTrue(result.outputSamples < result.inputSamples)
      assertTrue(result.outputSamples < 16_000 * 2)
      assertTrue(input.readBytes().contentEquals(originalBytes))
      WavPcmWindowSource(output).use { source ->
        assertEquals(result.outputSamples, source.sampleCount)
        assertTrue(rms(readAll(source)) > 0.05f)
      }
    } finally {
      input.delete()
      output.delete()
    }
  }

  @Test
  fun shortPauseBetweenSpeechIsKept() {
    val shortIn = writeWav(concat(sine(0.04f, 0.5), silence(0.2), sine(0.04f, 0.5)))
    val longIn = writeWav(concat(sine(0.04f, 0.5), silence(2.0), sine(0.04f, 0.5)))
    try {
      WavPcmWindowSource(shortIn).use { source ->
        assertEquals(1, MeetingAudioPreprocessor.speechKeepRanges(source).size)
      }
      WavPcmWindowSource(longIn).use { source ->
        assertEquals(2, MeetingAudioPreprocessor.speechKeepRanges(source).size)
      }
    } finally {
      shortIn.delete()
      longIn.delete()
    }
  }

  @Test
  fun silenceOnlyKeepsOriginalLength() {
    val input = writeWav(FloatArray(16_000))
    val output = Files.createTempFile("prep-silence", ".wav").toFile()
    try {
      val result = MeetingAudioPreprocessor.prepare(input, output)
      assertEquals(result.inputSamples, result.outputSamples)
      assertEquals(1f, result.gain.gain, 0f)
    } finally {
      input.delete()
      output.delete()
    }
  }

  @Test
  fun preparedAudioIsGainedTowardTarget() {
    val input = writeWav(concat(silence(0.8), sine(0.04f, 1.0), silence(0.8)))
    val output = Files.createTempFile("prep-gain", ".wav").toFile()
    try {
      MeetingAudioPreprocessor.prepare(input, output)
      WavPcmWindowSource(output).use { source ->
        val speechRms = rms(readAll(source))
        assertTrue(speechRms > 0.05f)
        for (sample in readAll(source)) {
          assertTrue(abs(sample) <= 1f)
        }
      }
    } finally {
      input.delete()
      output.delete()
    }
  }

  private fun sine(amplitude: Float, seconds: Double, sampleRate: Int = 16_000): FloatArray {
    val n = (seconds * sampleRate).toInt()
    return FloatArray(n) { i ->
      (amplitude * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
    }
  }

  private fun silence(seconds: Double, sampleRate: Int = 16_000): FloatArray {
    return FloatArray((seconds * sampleRate).toInt())
  }

  private fun concat(vararg parts: FloatArray): FloatArray {
    val out = FloatArray(parts.sumOf { it.size })
    var offset = 0
    for (part in parts) {
      part.copyInto(out, offset)
      offset += part.size
    }
    return out
  }

  private fun writeWav(samples: FloatArray, sampleRate: Int = 16_000): File {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + samples.size * 2)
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
    header.putInt(samples.size * 2)
    val bytes = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put(header.array())
    for (sample in samples) {
      val pcm = (sample.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
      bytes.putShort(pcm.toShort())
    }
    val file = Files.createTempFile("prep-in", ".wav").toFile()
    file.writeBytes(bytes.array())
    return file
  }

  private fun readAll(source: PcmWindowSource): FloatArray {
    val out = FloatArray(source.sampleCount.toInt())
    source.read(0, out)
    return out
  }

  private fun rms(samples: FloatArray): Float {
    var sumSq = 0.0
    for (sample in samples) sumSq += sample * sample.toDouble()
    return sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()
  }
}
