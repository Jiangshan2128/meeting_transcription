package com.example.meetingrecording.feature.insight

fun interface MeetingInsightAgentApi {
  suspend fun summarize(transcript: String): String
}
