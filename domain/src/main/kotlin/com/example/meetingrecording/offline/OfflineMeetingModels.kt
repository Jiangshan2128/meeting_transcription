package com.example.meetingrecording.offline

import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import java.io.File

/** 离线会后转写结果（与流式 Session 解耦）。 */
data class OfflineMeetingResult(
  val meetingId: String,
  val utterances: List<Utterance>,
  val plainText: String,
  val transcriptPath: String?,
  val audioPath: String?,
  val durationSec: Double,
  /** ASR 原始逐句结果，供评测页打开；未跑 ASR 时为空。 */
  val asrDeltas: List<AsrDelta> = emptyList(),
  /** Diar 原始说话人分段，供评测页打开；未跑 Diar 时为空。 */
  val diarTurns: List<SpeakerTurn> = emptyList(),
)

/**
 * 离线流水线接口：WAV 录音 → ASR + Diar + Fusion。
 * 实现放在 :data 的 offline 包；编排只依赖离线引擎接口，勿与流式 MeetingSession 混写。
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
