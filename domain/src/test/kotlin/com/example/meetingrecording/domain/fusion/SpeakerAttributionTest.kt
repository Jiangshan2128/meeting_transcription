package com.example.meetingrecording.domain.fusion

import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerAttributionTest {
  @Test
  fun assignsSpeakerByOverlap() {
    val roster = SpeakerRoster()
    val fusion = SpeakerAttribution(roster, speakerDelaySec = 0.0)
    fusion.onTurns(
      listOf(
        SpeakerTurn(0, 0.0, 2.0),
        SpeakerTurn(1, 2.0, 4.0),
      ),
    )
    fusion.onAsrDelta(AsrDelta("你好", 0.5, 1.2, isFinal = true, tokenStartsSec = null))
    fusion.onAudioSec(20.0)
    val (utterances, stable) = fusion.snapshot()
    assertEquals(1, utterances.size)
    assertEquals(0, utterances[0].speakerId)
    assertEquals("说话人1", utterances[0].displayName)
    assertEquals(1, stable)
  }

  @Test
  fun renameUpdatesDisplayNameOnly() {
    val roster = SpeakerRoster()
    roster.rename(0, "张三")
    assertEquals("张三", roster.displayName(0))
    assertTrue(roster.snapshot().containsKey(0))
  }

  @Test
  fun relabelsAfterDelayedDiarTurns() {
    val roster = SpeakerRoster()
    val fusion = SpeakerAttribution(roster, speakerDelaySec = 15.0)
    // ASR 先到、Diar 未到 → 未知
    fusion.onAsrDelta(AsrDelta("你好", 0.5, 1.2, isFinal = true, tokenStartsSec = null))
    fusion.onAudioSec(2.0)
    assertEquals(null, fusion.snapshot().first.single().speakerId)
    // Diar 晚到后，快照应回填说话人
    fusion.onTurns(listOf(SpeakerTurn(0, 0.0, 2.0)))
    val (utterances, _) = fusion.snapshot()
    assertEquals(0, utterances.single().speakerId)
    assertEquals("说话人1", utterances.single().displayName)
  }

  @Test
  fun relabelsStableUtteranceWhenDiarCatchesUp() {
    val roster = SpeakerRoster()
    val fusion = SpeakerAttribution(roster, speakerDelaySec = 5.0)
    fusion.onAsrDelta(AsrDelta("你好", 0.5, 1.2, isFinal = true, tokenStartsSec = null))
    // 错误/过早贴成说话人0，并已过 stable 窗口
    fusion.onTurns(listOf(SpeakerTurn(0, 0.0, 2.0)))
    fusion.onAudioSec(20.0)
    val first = fusion.snapshot()
    assertEquals(1, first.second) // stable
    assertEquals(0, first.first.single().speakerId)
    // Diar 追上后修正为说话人1：即使已 stable 也回写
    fusion.onTurns(listOf(SpeakerTurn(1, 0.0, 2.0)))
    val second = fusion.snapshot()
    assertEquals(1, second.first.single().speakerId)
    assertEquals("说话人2", second.first.single().displayName)
  }
}
