package com.example.meetingrecording.domain.event

/** 会中流式事件契约（对齐 PrimeMinutes 的 Flow 事件思路）。 */
sealed interface TranscriptEvent {
  data object Ready : TranscriptEvent

  data class Status(val message: String) : TranscriptEvent

  data class MicLevel(val level: Float) : TranscriptEvent

  data class ModelProgress(val fraction: Float, val label: String) : TranscriptEvent

  /**
   * 整表快照。[stable] 表示句尾已过说话人延迟、UI 可少闪；
   * 若 Diar 晚到，说话人仍可能被回写修正。
   */
  data class UtteranceSnapshot(
    val utterances: List<Utterance>,
    val stable: Int = 0,
  ) : TranscriptEvent

  data class Complete(
    val utterances: List<Utterance>,
    val speakerCount: Int? = null,
    val transcriptPath: String? = null,
    val audioExportPath: String? = null,
    /** 本轮评测目录名；识别结束后可上传到电脑打开 ASR / Diar 结果。 */
    val evalRunId: String? = null,
  ) : TranscriptEvent

  data class Failed(val error: String) : TranscriptEvent
}

data class Utterance(
  val index: Int,
  val text: String,
  val startSec: Double,
  val endSec: Double,
  val speakerId: Int? = null,
  val displayName: String? = null,
)
