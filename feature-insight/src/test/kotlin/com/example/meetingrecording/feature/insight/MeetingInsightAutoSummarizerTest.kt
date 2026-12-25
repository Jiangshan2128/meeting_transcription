package com.example.meetingrecording.feature.insight

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingInsightAutoSummarizerTest {

  private class FakeSettings(var enabled: Boolean) : AutoSummaryToggleStore {
    override fun isAutoSummaryEnabled(): Boolean = enabled
    override fun setAutoSummaryEnabled(enabled: Boolean) {
      this.enabled = enabled
    }
  }

  private class FakeWriter : MeetingInsightWriter {
    data class WriteCall(val meetingId: String, val insight: MeetingInsight)
    val calls = mutableListOf<WriteCall>()

    override fun write(meetingId: String, insight: MeetingInsight): String {
      calls += WriteCall(meetingId, insight)
      return "/Download/meeting/summary-$meetingId.json"
    }
  }

  private fun validJson(summary: String = "摘要"): String =
    """{"summary":"$summary","action_items":[],"open_questions":[],"risks":[]}"""

  private fun summarizer(
    enabled: Boolean = true,
    apiKey: String = "sk-test",
    agent: MeetingInsightAgentApi,
    writer: MeetingInsightWriter = FakeWriter(),
  ): MeetingInsightSummarizer = MeetingInsightSummarizer(
    settings = FakeSettings(enabled),
    configProvider = { DeepSeekConfig(apiKey) },
    agentFactory = { agent },
    writer = writer,
  )

  @Test
  fun skipsWhenToggleIsOff() = runTest {
    var calls = 0
    val result = summarizer(
      enabled = false,
      agent = MeetingInsightAgentApi { calls++; validJson() },
    ).summarizeIfEnabled("m1", "转写")

    assertTrue(result is MeetingInsightState.Skipped)
    assertEquals(0, calls)
  }

  @Test
  fun skipsWhenApiKeyIsMissing() = runTest {
    var calls = 0
    val result = summarizer(
      apiKey = "",
      agent = MeetingInsightAgentApi { calls++; validJson() },
    ).summarizeIfEnabled("m1", "转写")

    assertTrue(result is MeetingInsightState.Skipped)
    assertEquals(0, calls)
  }

  @Test
  fun skipsWhenTranscriptIsBlank() = runTest {
    var calls = 0
    val result = summarizer(
      agent = MeetingInsightAgentApi { calls++; validJson() },
    ).summarizeIfEnabled("m1", "   ")

    assertTrue(result is MeetingInsightState.Skipped)
    assertEquals(0, calls)
  }

  @Test
  fun failsWhenTranscriptIsTooLong() = runTest {
    var calls = 0
    val result = summarizer(
      agent = MeetingInsightAgentApi { calls++; validJson() },
    ).summarizeIfEnabled("m1", "x".repeat(50_001))

    assertTrue(result is MeetingInsightState.Failed)
    assertEquals(0, calls)
  }

  @Test
  fun savesValidatedJsonAndPublishesSavedState() = runTest {
    val writer = FakeWriter()
    val s = summarizer(
      agent = MeetingInsightAgentApi { validJson("成功摘要") },
      writer = writer,
    )

    val result = s.summarizeIfEnabled("m1", "转写内容")

    assertTrue(result is MeetingInsightState.Saved)
    assertTrue(s.state.value is MeetingInsightState.Saved)
    assertEquals(1, writer.calls.size)
    assertEquals("m1", writer.calls.single().meetingId)
    assertEquals("成功摘要", writer.calls.single().insight.summary)
  }

  @Test
  fun failsWithoutWritingWhenAgentReturnsInvalidJson() = runTest {
    val writer = FakeWriter()
    val result = summarizer(
      agent = MeetingInsightAgentApi { "not-json" },
      writer = writer,
    ).summarizeIfEnabled("m1", "转写内容")

    assertTrue(result is MeetingInsightState.Failed)
    assertTrue(writer.calls.isEmpty())
    assertTrue(result is MeetingInsightState.Failed && result.message.isNotBlank())
  }

  @Test
  fun failsWithoutLeakingApiKeyInStateWhenAgentThrows() = runTest {
    val apiKey = "sk-secret-value"
    val result = summarizer(
      apiKey = apiKey,
      agent = MeetingInsightAgentApi { throw IllegalStateException("network failed $apiKey") },
    ).summarizeIfEnabled("m1", "转写内容")

    assertTrue(result is MeetingInsightState.Failed)
    val message = (result as MeetingInsightState.Failed).message
    assertNotNull(message)
    assertTrue(message.contains("network failed"))
    assertTrue(!message.contains(apiKey))
  }
}
