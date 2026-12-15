package com.example.meetingrecording.data.diar.nemotron

import com.example.meetingrecording.domain.port.PcmWindowSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NemotronRunFileWindowTest {
  @Test
  fun runFileReadsOnlyBlockWindowsAndEmitsEveryFrame() {
    val samples = FloatArray(48_000) { (it % 101 - 50) / 100f }
    val source = TrackingSource(samples)
    val mel = MelFrontend(
      FloatArray(MelFrontend.N_MELS * MelFrontend.N_BINS),
      FloatArray(MelFrontend.WIN_LENGTH),
      retainFrames = false,
    )
    val diarizer = Nemotron3Diarizer(FakeEngine(), mel, FloatArray(Nemotron3Diarizer.HIDDEN), StreamConfig.OFFLINE)
    val steps = diarizer.runFile(source)
    assertEquals(samples.size / MelFrontend.HOP + 1, steps.sumOf { it.numFrames })
    assertEquals(3, source.reads)
    assertTrue("max read ${source.maxRead} of ${samples.size}", source.maxRead < samples.size)
  }

  private class TrackingSource(private val samples: FloatArray) : PcmWindowSource {
    override val sampleCount: Long = samples.size.toLong()
    var reads = 0
    var maxRead = 0

    override fun read(startSample: Long, dst: FloatArray) {
      reads++
      maxRead = maxOf(maxRead, dst.size)
      dst.fill(0f)
      if (startSample >= samples.size) return
      val start = startSample.toInt()
      System.arraycopy(samples, start, dst, 0, minOf(dst.size, samples.size - start))
    }
  }

  private class FakeEngine : Engine {
    override fun frontend(mel: FloatArray): FloatArray = FloatArray(13 * Nemotron3Diarizer.HIDDEN)

    override fun encoder(packed: FloatArray, bias: FloatArray, cos: FloatArray, sin: FloatArray): FloatArray =
      FloatArray(bias.size * 8 * Nemotron3Diarizer.NUM_SPEAKERS)

    override fun close() = Unit
  }
}
