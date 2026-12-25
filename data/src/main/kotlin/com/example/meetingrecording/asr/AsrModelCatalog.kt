package com.example.meetingrecording.asr

import android.content.Context
import org.json.JSONObject
import java.io.File

/** 配置文件中 backend 字段对应的离线 ASR 实现。 */
enum class OfflineAsrBackend(val configKey: String) {
  XASR("xasr"),
  FIRE_RED_ASR2_AED("fire_red_asr2_aed");

  companion object {
    fun fromConfig(value: String): OfflineAsrBackend {
      return entries.firstOrNull { it.configKey.equals(value.trim(), ignoreCase = true) }
        ?: error("不支持的 ASR backend: $value")
    }
  }
}

/** 配置文件中的一条 ASR 模型。 */
data class AsrModelOption(
  val id: String,
  val name: String,
  val backend: OfflineAsrBackend,
  val modelDir: String,
  val requiredFiles: List<String>,
  val description: String,
) {
  fun resolveDir(modelsRoot: File): File = File(modelsRoot, modelDir)

  fun missingFiles(modelsRoot: File): List<String> {
    val dir = resolveDir(modelsRoot)
    return requiredFiles.filterNot { File(dir, it).isFile }
  }

  fun isAvailable(modelsRoot: File): Boolean = missingFiles(modelsRoot).isEmpty()
}

/**
 * 从 `assets/asr_models.json` 读取界面展示的 ASR 模型列表。
 * 模型列表及各自的模型目录/必需文件都以该配置为准，界面与工厂共用同一份定义。
 */
object AsrModelCatalog {
  const val ASSET = "asr_models.json"

  fun load(context: Context): List<AsrModelOption> {
    val text = context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
    return parse(text)
  }

  internal fun parse(json: String): List<AsrModelOption> {
    val root = JSONObject(json)
    val array = root.optJSONArray("models") ?: error("$ASSET 缺少 models 数组")
    val models = ArrayList<AsrModelOption>(array.length())
    for (i in 0 until array.length()) {
      val item = array.getJSONObject(i)
      val files = item.optJSONArray("requiredFiles")
      val requiredFiles = if (files == null) {
        emptyList()
      } else {
        List(files.length()) { files.getString(it).trim() }.filter { it.isNotEmpty() }
      }
      val option = AsrModelOption(
        id = item.getString("id").trim(),
        name = item.getString("name").trim(),
        backend = OfflineAsrBackend.fromConfig(item.getString("backend")),
        modelDir = item.getString("modelDir").trim(),
        requiredFiles = requiredFiles,
        description = item.optString("description", "").trim(),
      )
      require(option.id.isNotEmpty()) { "$ASSET 存在空 id" }
      require(option.name.isNotEmpty()) { "ASR 模型 ${option.id} 缺少 name" }
      require(option.modelDir.isNotEmpty()) { "ASR 模型 ${option.id} 缺少 modelDir" }
      require(option.requiredFiles.isNotEmpty()) { "ASR 模型 ${option.id} 缺少 requiredFiles" }
      models += option
    }
    require(models.isNotEmpty()) { "$ASSET 的模型列表为空" }
    require(models.map { it.id }.distinct().size == models.size) { "$ASSET 存在重复的模型 id" }
    return models
  }
}
