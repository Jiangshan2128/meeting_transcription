package com.example.meetingrecording.domain.offline

import com.example.meetingrecording.domain.event.Utterance
import java.io.File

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
 * 离线流水线端口：WAV 录音 → ASR + Diar + Fusion。
 * 实现放在 data/offline，勿与流式 MeetingSession 混写。
 */
interface OfflineMeetingPipeline {
  /**
   * @param wav 16 kHz mono 16-bit PCM WAV；实现按窗口读取，不把整段 PCM 读进内存
   * @param onProgress 进度回调 0~1 + 文案，可空
   */
  suspend fun transcribe(
    meetingId: String,
    wav: File,
    onProgress: ((Float, String) -> Unit)? = null,
    runAsr: Boolean = true,
    runDiar: Boolean = true,
    runVoiceprint: Boolean = true,
  ): OfflineMeetingResult
}
