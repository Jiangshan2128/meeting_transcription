package com.example.meetingrecording.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class SpeechGainAnalyzerTest {
  @Test
  fun quietSpeechIsBoostedTowardTargetRms() {
    val source = ArrayPcmWindowSource(sine(amplitude = 0.04f, seconds = 1.0))
    val result = SpeechGainAnalyzer.analyze(source)
    assertTrue(result.gain > 1f)
    assertTrue(result.gain < SpeechGainAnalyzer.MAX_GAIN)
    val gained = GainPcmWindowSource(source, result)
    val speechRms = rms(readAll(gained))
    assertEquals(SpeechGainAnalyzer.TARGET_SPEECH_RMS, speechRms, 0.02f)
  }

  @Test
  fun alreadyLoudSpeechKeepsUnityGain() {
    val source = ArrayPcmWindowSource(sine(amplitude = 0.30f, seconds = 1.0))
    val result = SpeechGainAnalyzer.analyze(source)
    assertEquals(1f, result.gain, 0f)
    assertTrue(result.speechRms >= SpeechGainAnalyzer.TARGET_SPEECH_RMS)
  }

  @Test
  fun silenceAndNearSilenceAreNotBoosted() {
    val silence = SpeechGainAnalyzer.analyze(ArrayPcmWindowSource(FloatArray(16_000)))
    assertEquals(1f, silence.gain, 0f)
    assertEquals(0, silence.speechFrames)

    val nearSilence = SpeechGainAnalyzer.analyze(
      ArrayPcmWindowSource(sine(amplitude = 0.0004f, seconds = 1.0)),
    )
    assertEquals(1f, nearSilence.gain, 0f)
  }

  @Test
  fun sparseQuietSpeechAmongSilenceIsBoosted() {
    val samples = FloatArray(16_000 * 4) + sine(amplitude = 0.008f, seconds = 1.0) + FloatArray(16_000 * 4)
    val result = SpeechGainAnalyzer.analyze(ArrayPcmWindowSource(samples))
    assertTrue(result.speechFrames >= SpeechGainAnalyzer.MIN_SPEECH_FRAMES)
    assertEquals(SpeechGainAnalyzer.MAX_GAIN, result.gain, 0f)
  }

  @Test
  fun gainStopsAtConfiguredMaximum() {
    val source = ArrayPcmWindowSource(sine(amplitude = 0.008f, seconds = 1.0))
    val result = SpeechGainAnalyzer.analyze(source)
    assertEquals(SpeechGainAnalyzer.MAX_GAIN, result.gain, 0f)
  }

  @Test
  fun gainedSamplesStayInsideUnitRange() {
    val samples = sine(amplitude = 0.04f, seconds = 1.0)
    samples[100] = 0.95f
    val source = ArrayPcmWindowSource(samples)
    val gained = SpeechGainAnalyzer.wrap(source)
    val out = readAll(gained)
    for (sample in out) {
      assertTrue(sample in -1f..1f)
    }
    assertTrue(gained.result.gain > 1f)
    assertEquals(1f, abs(out[100]), 0f)
  }

  @Test
  fun wrappedWindowMatchesOriginalTimesGain() {
    val samples = sine(amplitude = 0.04f, seconds = 0.5)
    val source = ArrayPcmWindowSource(samples)
    val result = SpeechGainAnalyzer.analyze(source)
    val gained = GainPcmWindowSource(source, result)
    val window = FloatArray(320)
    gained.read(80, window)
    for (i in window.indices) {
      val expected = ((samples[80 + i] - result.dcOffset) * result.gain).coerceIn(-1f, 1f)
      assertEquals(expected, window[i], 1e-6f)
    }
  }

  @Test
  fun paddedTailStaysZeroAfterGain() {
    val source = ArrayPcmWindowSource(sine(amplitude = 0.04f, seconds = 0.2))
    val gained = SpeechGainAnalyzer.wrap(source)
    val tail = FloatArray(8) { 1f }
    gained.read(source.sampleCount - 3, tail)
    assertEquals(0f, tail[3], 0f)
    assertEquals(0f, tail[7], 0f)
  }

  private fun sine(amplitude: Float, seconds: Double, sampleRate: Int = 16_000): FloatArray {
    val n = (seconds * sampleRate).toInt()
    return FloatArray(n) { i ->
      (amplitude * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
    }
  }

  private fun readAll(source: PcmWindowSource): FloatArray {
    val out = FloatArray(source.sampleCount.toInt())
    source.read(0, out)
    return out
  }

  private fun rms(samples: FloatArray): Float {
    var sumSq = 0.0
    for (sample in samples) sumSq += sample * sample.toDouble()
    return sqrt(sumSq / samples.size).toFloat()
  }

  private class ArrayPcmWindowSource(private val samples: FloatArray) : PcmWindowSource {
    override val sampleCount: Long = samples.size.toLong()

    override fun read(startSample: Long, dst: FloatArray) {
      dst.fill(0f)
      if (startSample >= samples.size) return
      val start = startSample.toInt()
      System.arraycopy(samples, start, dst, 0, minOf(dst.size, samples.size - start))
    }
  }
}
