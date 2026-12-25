package com.example.meetingrecording.feature.insight

sealed interface MeetingInsightState {
  data object Idle : MeetingInsightState
  data object Running : MeetingInsightState
  data class Saved(val path: String) : MeetingInsightState
  data class Skipped(val reason: String) : MeetingInsightState
  data class Failed(val message: String) : MeetingInsightState
}
