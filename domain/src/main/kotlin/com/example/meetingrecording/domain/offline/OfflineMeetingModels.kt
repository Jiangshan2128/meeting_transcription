package com.example.meetingrecording.domain.offline

import com.example.meetingrecording.domain.event.Utterance

/** 离线会后转写结果（与流式 Session 解耦）。 */
data class OfflineMeetingResult(
  val meetingId: String,
  val utterances: List<Utterance>,
  val plainText: String,
  val transcriptPath: String?,
  val audioPath: String?,
  val durationSec: Double,
)

/**
 * 离线流水线端口：整段 PCM → ASR + Diar + Fusion。
 * 实现放在 data/offline，勿与流式 MeetingSession 混写。
 */
interface OfflineMeetingPipeline {
  /**
   * @param pcm16kMono 16 kHz mono float PCM（与在线同一格式）
   * @param onProgress 进度回调 0~1 + 文案，可空
   */
  suspend fun transcribe(
    meetingId: String,
    pcm16kMono: FloatArray,
    onProgress: ((Float, String) -> Unit)? = null,
    runAsr: Boolean = true,
    runDiar: Boolean = true,
  ): OfflineMeetingResult
}
