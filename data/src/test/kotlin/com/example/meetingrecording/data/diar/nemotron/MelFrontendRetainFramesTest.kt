package com.example.meetingrecording.data.diar.nemotron

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class MelFrontendRetainFramesTest {
  @Test
  fun offlineConfigKeepsNoMelFrames() {
    assertFalse(StreamConfig.OFFLINE.retainMelFrames)
    assertTrue(StreamConfig.LOW_LATENCY.retainMelFrames)
  }

  @Test
  fun blocksWithoutRetentionMatchRetainedFrames() {
    val melFilters = FloatArray(MelFrontend.N_MELS * MelFrontend.N_BINS) { (it % 97 + 1) / 1000f }
    val hann = FloatArray(MelFrontend.WIN_LENGTH) { 0.5f - 0.5f * sin(it * 2.0 * Math.PI / MelFrontend.WIN_LENGTH).toFloat() }
    val samples = FloatArray(32_000) { sin(it * 0.03).toFloat() * 0.5f }
    val retained = MelFrontend(melFilters, hann, retainFrames = true).apply {
      append(samples)
      close()
    }
    val discarded = MelFrontend(melFilters, hann, retainFrames = false).apply {
      append(samples)
      close()
    }
    val frames = samples.size / MelFrontend.HOP
    val expected = FloatArray(Nemotron3Diarizer.FRONTEND_FRAMES * MelFrontend.N_MELS)
    val actual = FloatArray(Nemotron3Diarizer.FRONTEND_FRAMES * MelFrontend.N_MELS)
    var first = 0
    while (first < frames) {
      val count = minOf(Nemotron3Diarizer.FRONTEND_FRAMES, frames - first)
      expected.fill(0f)
      actual.fill(0f)
      retained.frames(first, count, expected)
      discarded.frames(first, count, actual)
      assertArrayEquals(expected, actual, 0f)
      first += count
    }
  }
}
