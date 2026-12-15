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
    val retained = frontend(retainFrames = true).apply {
      append(samples)
      close()
    }
    val discarded = frontend(retainFrames = false).apply {
      append(samples)
      close()
    }
    assertBlocksEqual(retained, discarded, samples.size / MelFrontend.HOP)
  }

  @Test
  fun attachedSourceMatchesAppendedPreEmphasis() {
    val appended = frontend(retainFrames = false).apply {
      append(samples)
      close()
    }
    val attached = frontend(retainFrames = false).apply {
      attachSource(samples)
      close()
    }
    // include the frame centered at the end of the stream (closed zero padding)
    assertBlocksEqual(appended, attached, samples.size / MelFrontend.HOP + 1)
  }

  private fun assertBlocksEqual(expected: MelFrontend, actual: MelFrontend, frames: Int) {
    val expectedRows = FloatArray(Nemotron3Diarizer.FRONTEND_FRAMES * MelFrontend.N_MELS)
    val actualRows = FloatArray(Nemotron3Diarizer.FRONTEND_FRAMES * MelFrontend.N_MELS)
    var first = 0
    while (first < frames) {
      val count = minOf(Nemotron3Diarizer.FRONTEND_FRAMES, frames - first)
      expectedRows.fill(0f)
      actualRows.fill(0f)
      expected.frames(first, count, expectedRows)
      actual.frames(first, count, actualRows)
      assertArrayEquals(expectedRows, actualRows, 0f)
      first += count
    }
  }

  private fun frontend(retainFrames: Boolean) = MelFrontend(melFilters, hann, retainFrames = retainFrames)

  private companion object {
    val melFilters = FloatArray(MelFrontend.N_MELS * MelFrontend.N_BINS) { (it % 97 + 1) / 1000f }
    val hann = FloatArray(MelFrontend.WIN_LENGTH) {
      0.5f - 0.5f * sin(it * 2.0 * Math.PI / MelFrontend.WIN_LENGTH).toFloat()
    }
    val samples = FloatArray(32_000) { sin(it * 0.03).toFloat() * 0.5f }
  }
}
