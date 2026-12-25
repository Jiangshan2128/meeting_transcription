package com.example.meetingrecording.offline

import android.util.Log
import com.example.meetingrecording.asr.OfflineAsrEngine
import com.example.meetingrecording.audio.SpeechGainAnalyzer
import com.example.meetingrecording.audio.WavPcmWindowSource
import com.example.meetingrecording.diar.OfflineDiarizationEngine
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.fusion.SpeakerAttribution
import com.example.meetingrecording.domain.fusion.SpeakerRoster
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.port.TranscriptStore
import com.example.meetingrecording.voiceprint.VoiceprintAttribution
import java.io.File
import java.util.Locale

/**
 * 离线会后转写编排：
 * VAD+OfflineASR → Diar 批处理 → 共用 [SpeakerAttribution] → 落盘。
 * 只依赖 [OfflineAsrEngine] / [OfflineDiarizationEngine] 接口，不感知模型目录和实现；
 * 不依赖流式 MeetingSession / OnlineRecognizer。
 */
class DefaultOfflineMeetingPipeline(
  private val asrEngine: OfflineAsrEngine,
  private val diarEngine: OfflineDiarizationEngine,
  private val store: TranscriptStore,
  private val sampleRate: Int = 16_000,
  /** 可选：有已登记声纹时，用声纹识别给说话人贴真实名字；null 则保持匿名。 */
  private val voiceprintAttribution: VoiceprintAttribution? = null,
  /** ASR 全部句子出来后立刻调用，早于声音分离。失败只记日志，不打断后续贴标签。 */
  private val onAsrResult: (suspend (meetingId: String, deltas: List<AsrDelta>) -> Unit)? = null,
  /** Diar + Fusion 完成后逐句调用（含文字与 speakerId），用于输出可查看的 Diar 文本。 */
  private val onDiarResult: (suspend (meetingId: String, utterances: List<Utterance>) -> Unit)? = null,
) : OfflineMeetingPipeline {

  override suspend fun transcribe(
    meetingId: String,
    wav: File,
    onProgress: ((Float, String) -> Unit)?,
    runAsr: Boolean,
    runDiar: Boolean,
    runVoiceprint: Boolean,
  ): OfflineMeetingResult {
    return WavPcmWindowSource(wav).use { pcm ->
      val durationSec = pcm.sampleCount / sampleRate.toDouble()
      Log.i(
        TAG,
        "离线流水线开始 meeting=$meetingId samples=${pcm.sampleCount} duration=${"%.1f".format(durationSec)}s " +
          "wav=${wav.absolutePath} asr=$runAsr diar=$runDiar voiceprint=$runVoiceprint",
      )
      onProgress?.invoke(0.02f, "开始处理…")
      onProgress?.invoke(0.03f, "分析音量…")
      val gained = SpeechGainAnalyzer.wrap(pcm, sampleRate)
      Log.i(
        TAG,
        "识别增益 speechRms=${"%.4f".format(gained.result.speechRms)} " +
          "peak=${"%.4f".format(gained.result.peak)} gain=${"%.2f".format(gained.result.gain)} " +
          "dc=${"%.5f".format(gained.result.dcOffset)} speechFrames=${gained.result.speechFrames}",
      )

      val deltas = if (runAsr) {
        asrEngine.transcribe(gained, sampleRate) { f, msg ->
          onProgress?.invoke(f.coerceIn(0f, 0.45f), msg)
        }
      } else {
        onProgress?.invoke(0.45f, "已跳过 ASR")
        emptyList()
      }
      val saveAsr = onAsrResult
      if (runAsr && saveAsr != null) {
        runCatching { saveAsr.invoke(meetingId, deltas) }
          .onFailure { Log.e(TAG, "保存 ASR 文本失败", it) }
      }

      val turns = if (runDiar) {
        diarEngine.diarize(gained, sampleRate) { f, msg ->
          onProgress?.invoke(f.coerceIn(0.45f, 0.90f), msg)
        }
      } else {
        onProgress?.invoke(0.90f, "已跳过说话人分离")
        emptyList()
      }

      onProgress?.invoke(0.92f, "融合说话人…")
      val roster = SpeakerRoster()
      if (runDiar && runVoiceprint) {
        voiceprintAttribution?.let { vp ->
          onProgress?.invoke(0.915f, "识别说话人声纹…")
          runCatching { vp.labelTurns(gained, sampleRate, turns) }
            .onSuccess { labels -> for ((id, name) in labels) roster.rename(id, name) }
            .onFailure { Log.w(TAG, "声纹标注失败，保持匿名: ${it.message}") }
        }
      }
      val (utterances, plain) = if (runAsr) {
        val fusion = SpeakerAttribution(roster, speakerDelaySec = 0.0)
        fusion.onAudioSec(durationSec)
        fusion.onTurns(turns)
        for (delta in deltas) {
          if (delta.text.isNotBlank()) fusion.onAsrDelta(delta)
        }
        val (labeled, _) = fusion.snapshot()
        labeled to fusion.renderPlainText(labeled)
      } else if (runDiar) {
        val labeled = turns.mapIndexed { index, turn ->
          Utterance(
            index = index,
            text = String.format(Locale.US, "%.2f–%.2f s", turn.startSec, turn.endSec),
            startSec = turn.startSec,
            endSec = turn.endSec,
            speakerId = turn.speakerId,
            displayName = roster.displayName(turn.speakerId),
          )
        }
        val text = labeled.joinToString("\n") { "[${it.displayName}] ${it.text}" }
        labeled to text
      } else {
        emptyList<Utterance>() to ""
      }
      // Diar 的逐句文字结果（文字 - speakerId），与最终转写分开落盘，便于核对说话人归属。
      val saveDiar = onDiarResult
      if (runDiar && saveDiar != null) {
        runCatching { saveDiar.invoke(meetingId, utterances) }
          .onFailure { Log.e(TAG, "保存 Diar 文本失败", it) }
      }
      val path = if (plain.isNotBlank()) {
        runCatching { store.save(meetingId, plain) }.getOrNull()
      } else {
        null
      }
      onProgress?.invoke(1f, "完成")
      Log.i(
        TAG,
        "离线流水线完成 utt=${utterances.size} turns=${turns.size} path=$path",
      )
      OfflineMeetingResult(
        meetingId = meetingId,
        utterances = utterances,
        plainText = plain,
        transcriptPath = path,
        audioPath = null,
        durationSec = durationSec,
        asrDeltas = deltas,
        diarTurns = turns,
      )
    }
  }

  companion object {
    private const val TAG = "AdaTest"
  }
}
