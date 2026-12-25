package com.example.meetingrecording.feature.insight

import com.google.adk.kt.models.LlmRequest
import com.google.adk.kt.models.LlmResponse
import com.google.adk.kt.models.Model
import com.google.adk.kt.types.Content
import com.google.adk.kt.types.Part
import com.google.adk.kt.types.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingInsightAgentTest {

  private class FakeModel(private val responses: List<LlmResponse>) : Model {
    override val name: String = "deepseek-chat"
    val requests = mutableListOf<LlmRequest>()

    override fun generateContent(request: LlmRequest, stream: Boolean): Flow<LlmResponse> {
      requests += request
      return flowOf(*responses.toTypedArray())
    }
  }

  @Test
  fun systemInstructionContainsSchemaAndThreeFewShots() {
    val prompt = MeetingInsightPrompt.systemInstruction
    assertTrue(prompt.contains("schema_version"))
    assertTrue(prompt.contains("action_items"))
    assertTrue(prompt.contains("open_questions"))
    assertTrue(prompt.contains("risks"))
    assertTrue(prompt.contains("示例 1"))
    assertTrue(prompt.contains("示例 2"))
    assertTrue(prompt.contains("示例 3"))
    assertTrue(prompt.contains("不要输出 Markdown"))
  }

  @Test
  fun sendsTranscriptToAdkModelAndReturnsOnlyFinalResponse() = runBlocking {
    val partial = LlmResponse(
      content = Content(role = Role.MODEL, parts = listOf(Part(text = "partial-"))),
      partial = true,
    )
    val final = LlmResponse(
      content = Content(
        role = Role.MODEL,
        parts = listOf(Part(text = """{"summary":"最终结果","action_items":[],"open_questions":[],"risks":[]}""")),
      ),
      partial = false,
    )
    val model = FakeModel(listOf(partial, final))

    val text = MeetingInsightAgent(model).summarize(
      "[张工] 这个版本先不做，等下周确认预算。",
    )

    assertEquals("""{"summary":"最终结果","action_items":[],"open_questions":[],"risks":[]}""", text)
    assertEquals(1, model.requests.size)
    val sentText = model.requests.single().contents
      .flatMap { it.parts }
      .mapNotNull { it.text }
      .joinToString("\n")
    assertTrue(sentText.contains("[张工] 这个版本先不做"))
  }
}
