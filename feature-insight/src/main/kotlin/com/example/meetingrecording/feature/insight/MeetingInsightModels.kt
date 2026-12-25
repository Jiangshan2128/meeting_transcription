package com.example.meetingrecording.feature.insight

enum class InsightImportance(val jsonValue: String) {
  HIGH("high"),
  MEDIUM("medium"),
  LOW("low");

  companion object {
    fun fromJson(value: String): InsightImportance {
      return entries.firstOrNull { it.jsonValue.equals(value.trim(), ignoreCase = true) }
        ?: throw IllegalArgumentException("不支持的 importance: $value")
    }
  }
}

data class ActionItem(
  val id: String,
  val task: String,
  val owner: String,
  val deadline: String,
  val importance: InsightImportance,
)

data class InsightPoint(
  val id: String,
  val text: String,
  val importance: InsightImportance,
)

data class MeetingInsight(
  val schemaVersion: String = "1.0",
  val summary: String,
  val actionItems: List<ActionItem>,
  val openQuestions: List<InsightPoint>,
  val risks: List<InsightPoint>,
)
