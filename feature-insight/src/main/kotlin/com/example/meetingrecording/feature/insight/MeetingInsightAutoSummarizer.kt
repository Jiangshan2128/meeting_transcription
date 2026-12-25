package com.example.meetingrecording.feature.insight

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 自动总结的协调逻辑；所有外部依赖可注入，便于单测。
 */
class MeetingInsightSummarizer(
  private val settings: AutoSummaryToggleStore,
  private val configProvider: () -> DeepSeekConfig,
  private val agentFactory: (String) -> MeetingInsightAgentApi,
  private val writer: MeetingInsightWriter,
  private val stateSink: MutableStateFlow<MeetingInsightState> =
    MutableStateFlow(MeetingInsightState.Idle),
) {
  val state: StateFlow<MeetingInsightState> = stateSink.asStateFlow()

  suspend fun summarizeIfEnabled(meetingId: String, transcript: String): MeetingInsightState {
    if (!settings.isAutoSummaryEnabled()) {
      return skip("总结开关未开启")
    }

    val config = runCatching { configProvider() }.getOrElse {
      val failed = MeetingInsightState.Failed("读取 DeepSeek 配置失败")
      stateSink.value = failed
      return failed
    }
    if (!config.isConfigured) {
      return skip("未配置 DeepSeek API Key")
    }

    val text = transcript.trim()
    if (text.isEmpty()) {
      return skip("转写文本为空")
    }
    if (text.length > MAX_TRANSCRIPT_CHARS) {
      val failed = MeetingInsightState.Failed("转写文本超过 ${MAX_TRANSCRIPT_CHARS} 字符，暂不支持自动总结")
      stateSink.value = failed
      return failed
    }

    stateSink.value = MeetingInsightState.Running
    return try {
      val raw = agentFactory(config.apiKey).summarize(text)
      val insight = MeetingInsightJson.decode(raw)
      val path = writer.write(meetingId, insight)
      val saved = MeetingInsightState.Saved(path)
      stateSink.value = saved
      saved
    } catch (ce: CancellationException) {
      stateSink.value = MeetingInsightState.Idle
      throw ce
    } catch (t: Throwable) {
      val failed = MeetingInsightState.Failed(failureMessage(t, config.apiKey))
      stateSink.value = failed
      failed
    }
  }

  private fun skip(reason: String): MeetingInsightState {
    val skipped = MeetingInsightState.Skipped(reason)
    stateSink.value = skipped
    return skipped
  }

  private fun failureMessage(t: Throwable, apiKey: String): String {
    val raw = t.message?.trim().orEmpty().ifEmpty { t::class.java.simpleName }
    val safe = if (apiKey.isNotBlank()) raw.replace(apiKey, "***") else raw
    return "总结失败: $safe"
  }

  companion object {
    const val MAX_TRANSCRIPT_CHARS = 50_000
  }
}

/**
 * Service 和 UI 共用的 production 入口；状态由同一个 StateFlow 发布。
 */
object MeetingInsightAutoSummarizer {
  private val _state = MutableStateFlow<MeetingInsightState>(MeetingInsightState.Idle)
  val state: StateFlow<MeetingInsightState> = _state.asStateFlow()

  suspend fun summarizeIfEnabled(
    context: Context,
    meetingId: String,
    transcript: String,
    outputDir: String,
  ): MeetingInsightState {
    val appContext = context.applicationContext
    return MeetingInsightSummarizer(
      settings = DeepSeekSettingsStore(appContext),
      configProvider = { DeepSeekConfig.load(appContext) },
      agentFactory = { apiKey -> MeetingInsightAgent.create(apiKey) },
      writer = InsightFileWriter(appContext, outputDir),
      stateSink = _state,
    ).summarizeIfEnabled(meetingId, transcript)
  }
}
