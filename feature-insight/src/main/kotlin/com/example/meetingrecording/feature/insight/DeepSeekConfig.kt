package com.example.meetingrecording.feature.insight

import android.content.Context
import java.io.StringReader
import java.util.Properties

data class DeepSeekConfig(val apiKey: String) {
  val isConfigured: Boolean get() = apiKey.isNotBlank()

  companion object {
    const val ASSET = "deepseek_config.properties"
    private const val KEY_API_KEY = "apiKey"

    fun load(context: Context): DeepSeekConfig {
      val text = runCatching {
        context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
      }.getOrNull() ?: return DeepSeekConfig("")
      return parse(text)
    }

    fun parse(text: String): DeepSeekConfig {
      val properties = Properties()
      properties.load(StringReader(text))
      return DeepSeekConfig(properties.getProperty(KEY_API_KEY).orEmpty().trim())
    }
  }
}
