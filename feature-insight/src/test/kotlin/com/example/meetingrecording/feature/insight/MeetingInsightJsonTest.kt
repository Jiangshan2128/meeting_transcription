package com.example.meetingrecording.feature.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingInsightJsonTest {

  @Test
  fun decodesValidSchema() {
    val insight = MeetingInsightJson.decode(
      """
      {
        "schema_version": "1.0",
        "summary": "会议摘要",
        "action_items": [
          {
            "id": "a1",
            "task": "输出方案",
            "owner": "张工",
            "deadline": "本周五",
            "importance": "high"
          }
        ],
        "open_questions": [
          {"id": "q1", "text": "预算是否确认", "importance": "medium"}
        ],
        "risks": [
          {"id": "r1", "text": "交期风险", "importance": "low"}
        ]
      }
      """.trimIndent(),
    )

    assertEquals("1.0", insight.schemaVersion)
    assertEquals("会议摘要", insight.summary)
    assertEquals(1, insight.actionItems.size)
    assertEquals("输出方案", insight.actionItems.single().task)
    assertEquals("张工", insight.actionItems.single().owner)
    assertEquals("本周五", insight.actionItems.single().deadline)
    assertEquals(InsightImportance.HIGH, insight.actionItems.single().importance)
    assertEquals("预算是否确认", insight.openQuestions.single().text)
    assertEquals(InsightImportance.LOW, insight.risks.single().importance)
  }

  @Test
  fun normalizesMissingOptionalFields() {
    val insight = MeetingInsightJson.decode(
      """
      {
        "summary": "只有摘要",
        "action_items": [
          {"task": "补负责人", "importance": "HIGH"},
          {"task": "补时间"}
        ]
      }
      """.trimIndent(),
    )

    assertEquals("1.0", insight.schemaVersion)
    assertEquals("只有摘要", insight.summary)
    assertEquals(listOf("a1", "a2"), insight.actionItems.map { it.id })
    assertEquals("", insight.actionItems[0].owner)
    assertEquals("", insight.actionItems[0].deadline)
    assertEquals(InsightImportance.HIGH, insight.actionItems[0].importance)
    assertEquals(InsightImportance.MEDIUM, insight.actionItems[1].importance)
    assertTrue(insight.openQuestions.isEmpty())
    assertTrue(insight.risks.isEmpty())
  }

  @Test
  fun stripsMarkdownFence() {
    val insight = MeetingInsightJson.decode(
      """
      ```json
      {"summary": "围栏内 JSON", "action_items": [], "open_questions": [], "risks": []}
      ```
      """.trimIndent(),
    )
    assertEquals("围栏内 JSON", insight.summary)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsMissingSummary() {
    MeetingInsightJson.decode("""{"action_items": [], "open_questions": [], "risks": []}""")
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsInvalidImportance() {
    MeetingInsightJson.decode("""{"summary": "x", "action_items": [{"task": "a", "importance": "urgent"}]}""")
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsWrongFieldType() {
    MeetingInsightJson.decode("""{"summary": 123}""")
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsMalformedJson() {
    MeetingInsightJson.decode("""{"summary": "x",}""")
  }

  @Test
  fun prettyEncodeRoundTrips() {
    val original = MeetingInsight(
      schemaVersion = "1.0",
      summary = "摘要",
      actionItems = listOf(
        ActionItem("a1", "任务", "李工", "下周三", InsightImportance.HIGH),
      ),
      openQuestions = listOf(InsightPoint("q1", "问题", InsightImportance.MEDIUM)),
      risks = listOf(InsightPoint("r1", "风险", InsightImportance.LOW)),
    )
    val encoded = MeetingInsightJson.encodePretty(original)
    assertTrue(encoded.contains("\n"))
    assertEquals(original, MeetingInsightJson.decode(encoded))
  }
}
