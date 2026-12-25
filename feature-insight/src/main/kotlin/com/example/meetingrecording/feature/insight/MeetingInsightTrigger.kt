package com.example.meetingrecording.feature.insight

object MeetingInsightTrigger {
  fun shouldSummarize(runAsr: Boolean, transcript: String): Boolean =
    runAsr && transcript.isNotBlank()
}
