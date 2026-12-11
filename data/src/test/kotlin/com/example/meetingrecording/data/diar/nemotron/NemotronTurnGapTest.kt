package com.example.meetingrecording.data.diar.nemotron

import org.junit.Assert.assertEquals
import org.junit.Test

class NemotronTurnGapTest {
  @Test
  fun gapShorterThanQuarterSecondMergesSameSpeaker() {
    // 0.24 秒 = 24 帧，不满 0.25 秒，并成一条，空隙也算进去
    val frames = 200
    val logits = logits(frames) { frame, speaker ->
      speaker == 0 && (frame < 100 || frame >= 124)
    }
    val segs = Nemotron3Diarizer.segments(logits, frames)
    assertEquals(listOf(intArrayOf(0, 200, 0).toList()), segs.map { it.toList() })
  }

  @Test
  fun gapOfQuarterSecondSplitsAndDropsTheSilence() {
    // 停满 25 帧（0.25 秒）才切开，静音帧不计入 turn
    val frames = 150
    val logits = logits(frames) { frame, speaker ->
      speaker == 0 && (frame < 100 || frame >= 125)
    }
    val segs = Nemotron3Diarizer.segments(logits, frames)
    assertEquals(
      listOf(intArrayOf(0, 100, 0).toList(), intArrayOf(125, 150, 0).toList()),
      segs.map { it.toList() },
    )
  }

  @Test
  fun interruptionInsideShortGapKeepsItsOwnTurn() {
    val frames = 200
    val logits = logits(frames) { frame, speaker ->
      when (speaker) {
        0 -> frame < 100 || frame >= 120
        1 -> frame in 100 until 120
        else -> false
      }
    }
    val segs = Nemotron3Diarizer.segments(logits, frames)
    assertEquals(
      listOf(intArrayOf(0, 200, 0).toList(), intArrayOf(100, 120, 1).toList()),
      segs.map { it.toList() },
    )
  }

  @Test
  fun endOfAudioClosesTurnWithoutTrailingSilence() {
    val frames = 110
    val logits = logits(frames) { frame, speaker -> speaker == 0 && frame < 100 }
    val segs = Nemotron3Diarizer.segments(logits, frames)
    assertEquals(listOf(intArrayOf(0, 100, 0).toList()), segs.map { it.toList() })
  }

  private fun logits(frames: Int, active: (frame: Int, speaker: Int) -> Boolean): FloatArray {
    val out = FloatArray(frames * Nemotron3Diarizer.NUM_SPEAKERS)
    for (frame in 0 until frames) {
      for (speaker in 0 until Nemotron3Diarizer.NUM_SPEAKERS) {
        out[frame * Nemotron3Diarizer.NUM_SPEAKERS + speaker] =
          if (active(frame, speaker)) 10f else -10f
      }
    }
    return out
  }
}
