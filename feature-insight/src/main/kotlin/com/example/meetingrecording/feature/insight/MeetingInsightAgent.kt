package com.example.meetingrecording.feature.insight

import com.google.adk.kt.agents.Instruction
import com.google.adk.kt.agents.LlmAgent
import com.google.adk.kt.models.Model
import com.google.adk.kt.models.openai.ChatCompletions
import com.google.adk.kt.runners.InMemoryRunner
import com.google.adk.kt.sessions.InMemorySessionService
import com.google.adk.kt.types.Content
import com.google.adk.kt.types.HttpOptions
import com.google.adk.kt.types.Part
import com.google.adk.kt.types.Role
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class MeetingInsightAgent(
  private val model: Model,
) : MeetingInsightAgentApi {
  private val agent = LlmAgent(
    name = "meeting_insight_agent",
    description = "Extract structured meeting insights from a transcript.",
    model = model,
    instruction = Instruction(MeetingInsightPrompt.systemInstruction),
  )

  override suspend fun summarize(transcript: String): String {
    val runner = InMemoryRunner(
      agent = agent,
      sessionService = InMemorySessionService(),
    )
    val out = StringBuilder()
    runner.runAsync(
      userId = "local",
      sessionId = UUID.randomUUID().toString(),
      newMessage = Content(
        role = Role.USER,
        parts = listOf(Part(text = transcript)),
      ),
    ).collect { event ->
      event.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
        throw IllegalStateException("ADK agent error: $error")
      }
      if (!event.isFinalResponse) return@collect
      event.content?.parts?.forEach { part ->
        val text = part.text
        if (!text.isNullOrBlank()) out.append(text)
      }
    }
    return out.toString()
  }

  companion object {
    const val MODEL_NAME = "deepseek-chat"
    const val BASE_URL = "https://api.deepseek.com"

    fun create(apiKey: String): MeetingInsightAgent {
      require(apiKey.isNotBlank()) { "缺少 DeepSeek API Key" }
      val model = ChatCompletions(
        name = MODEL_NAME,
        apiKey = apiKey,
        httpOptions = HttpOptions(
          baseUrl = BASE_URL,
          timeout = 60.seconds,
        ),
      )
      return MeetingInsightAgent(model)
    }
  }
}
