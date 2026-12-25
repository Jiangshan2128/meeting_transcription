package com.example.meetingrecording.feature.insight

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingInsightTriggerTest {

  @Test
  fun summarizesOnlyWhenAsrRanAndTextIsNotBlank() {
    assertTrue(MeetingInsightTrigger.shouldSummarize(runAsr = true, transcript = "转写"))
    assertFalse(MeetingInsightTrigger.shouldSummarize(runAsr = false, transcript = "转写"))
    assertFalse(MeetingInsightTrigger.shouldSummarize(runAsr = true, transcript = "  "))
  }
}
