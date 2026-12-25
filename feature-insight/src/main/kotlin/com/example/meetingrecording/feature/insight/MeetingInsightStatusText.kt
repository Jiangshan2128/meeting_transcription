package com.example.meetingrecording.feature.insight

internal fun insightStatusText(state: MeetingInsightState): String = when (state) {
  MeetingInsightState.Idle -> "等待转写完成"
  MeetingInsightState.Running -> "正在生成结构化摘要…"
  is MeetingInsightState.Saved -> "已保存：${state.path}"
  is MeetingInsightState.Skipped -> "已跳过：${state.reason}"
  is MeetingInsightState.Failed -> "失败：${state.message}"
}
