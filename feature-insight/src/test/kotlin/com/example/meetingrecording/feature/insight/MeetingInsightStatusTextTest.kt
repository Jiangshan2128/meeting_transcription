package com.example.meetingrecording.feature.insight

import org.junit.Assert.assertEquals
import org.junit.Test

class MeetingInsightStatusTextTest {

  @Test
  fun formatsAllStates() {
    assertEquals("等待转写完成", insightStatusText(MeetingInsightState.Idle))
    assertEquals("正在生成结构化摘要…", insightStatusText(MeetingInsightState.Running))
    assertEquals("已保存：/a/summary.json", insightStatusText(MeetingInsightState.Saved("/a/summary.json")))
    assertEquals("已跳过：开关关闭", insightStatusText(MeetingInsightState.Skipped("开关关闭")))
    assertEquals("失败：网络错误", insightStatusText(MeetingInsightState.Failed("网络错误")))
  }
}
