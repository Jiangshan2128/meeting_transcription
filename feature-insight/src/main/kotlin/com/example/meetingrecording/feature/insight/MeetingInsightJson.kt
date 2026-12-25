package com.example.meetingrecording.feature.insight

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object MeetingInsightJson {
  const val SCHEMA_VERSION = "1.0"

  private val json = Json { prettyPrint = true }
  private val MARKDOWN_FENCE = Regex(
    "^```(?:json)?\\s*(.*?)\\s*```$",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
  )

  fun decode(raw: String): MeetingInsight {
    val text = stripMarkdownFence(raw)
    val element = try {
      Json.parseToJsonElement(text)
    } catch (t: Throwable) {
      throw IllegalArgumentException("结构化摘要不是合法 JSON: ${t.message}", t)
    }
    val root = element as? JsonObject
      ?: throw IllegalArgumentException("结构化摘要必须是 JSON 对象")

    val schemaVersion = root.optionalString("schema_version")
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
      ?: SCHEMA_VERSION
    require(schemaVersion == SCHEMA_VERSION) { "不支持的 schema_version: $schemaVersion" }

    val summary = root.requiredString("summary").trim()
    require(summary.isNotEmpty()) { "summary 不能为空" }

    val actionItems = root.optionalObjectArray("action_items")?.mapIndexed { index, item ->
      parseActionItem(item, index)
    }.orEmpty()
    val openQuestions = root.optionalObjectArray("open_questions")?.mapIndexed { index, item ->
      parsePoint(item, index, idPrefix = "q")
    }.orEmpty()
    val risks = root.optionalObjectArray("risks")?.mapIndexed { index, item ->
      parsePoint(item, index, idPrefix = "r")
    }.orEmpty()

    return MeetingInsight(
      schemaVersion = schemaVersion,
      summary = summary,
      actionItems = actionItems,
      openQuestions = openQuestions,
      risks = risks,
    )
  }

  fun encodePretty(insight: MeetingInsight): String {
    val root = buildJsonObject {
      put("schema_version", insight.schemaVersion)
      put("summary", insight.summary)
      put("action_items", buildJsonArray {
        for (item in insight.actionItems) {
          add(buildJsonObject {
            put("id", item.id)
            put("task", item.task)
            put("owner", item.owner)
            put("deadline", item.deadline)
            put("importance", item.importance.jsonValue)
          })
        }
      })
      put("open_questions", buildJsonArray {
        for (point in insight.openQuestions) {
          add(buildJsonObject {
            put("id", point.id)
            put("text", point.text)
            put("importance", point.importance.jsonValue)
          })
        }
      })
      put("risks", buildJsonArray {
        for (point in insight.risks) {
          add(buildJsonObject {
            put("id", point.id)
            put("text", point.text)
            put("importance", point.importance.jsonValue)
          })
        }
      })
    }
    return json.encodeToString(JsonElement.serializer(), root)
  }

  private fun parseActionItem(root: JsonObject, index: Int): ActionItem {
    val task = root.requiredString("task").trim()
    require(task.isNotEmpty()) { "action_items[$index].task 不能为空" }
    return ActionItem(
      id = root.optionalString("id")?.trim()?.ifEmpty { "a${index + 1}" } ?: "a${index + 1}",
      task = task,
      owner = root.optionalString("owner")?.trim().orEmpty(),
      deadline = root.optionalString("deadline")?.trim().orEmpty(),
      importance = root.optionalImportance(),
    )
  }

  private fun parsePoint(root: JsonObject, index: Int, idPrefix: String): InsightPoint {
    val text = root.requiredString("text").trim()
    require(text.isNotEmpty()) { "points[$index].text 不能为空" }
    return InsightPoint(
      id = root.optionalString("id")?.trim()?.ifEmpty { "$idPrefix${index + 1}" }
        ?: "$idPrefix${index + 1}",
      text = text,
      importance = root.optionalImportance(),
    )
  }

  private fun JsonObject.optionalImportance(): InsightImportance {
    val value = optionalString("importance")?.trim()
    return if (value.isNullOrEmpty()) InsightImportance.MEDIUM else InsightImportance.fromJson(value)
  }

  private fun JsonObject.requiredString(key: String): String {
    return optionalString(key) ?: throw IllegalArgumentException("缺少字段: $key")
  }

  private fun JsonObject.optionalString(key: String): String? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    val primitive = value as? JsonPrimitive
      ?: throw IllegalArgumentException("$key 必须是字符串")
    if (!primitive.isString) throw IllegalArgumentException("$key 必须是字符串")
    return primitive.content
  }

  private fun JsonObject.optionalObjectArray(key: String): List<JsonObject>? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    val array = value as? JsonArray ?: throw IllegalArgumentException("$key 必须是数组")
    return array.mapIndexed { index, element ->
      element as? JsonObject ?: throw IllegalArgumentException("$key[$index] 必须是对象")
    }
  }

  private fun stripMarkdownFence(raw: String): String {
    val trimmed = raw.trim()
    return MARKDOWN_FENCE.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
  }
}
