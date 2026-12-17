package com.example.meetingrecording.data.offline

import android.util.Log
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.fusion.SpeakerAttribution
import com.example.meetingrecording.domain.fusion.SpeakerRoster
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.offline.OfflineMeetingPipeline
import com.example.meetingrecording.domain.offline.OfflineMeetingResult
import com.example.meetingrecording.domain.port.TranscriptStore
import com.example.meetingrecording.domain.voiceprint.VoiceprintAttribution
import java.io.File
import java.util.Locale

/**
 * 离线会后转写编排：
 * VAD+OfflineASR → Diar 批处理 → 共用 [SpeakerAttribution] → 落盘。
 * 不依赖流式 MeetingSession / OnlineRecognizer。
 */
class DefaultOfflineMeetingPipeline(
  private val xasrOfflineDir: File,
  private val vadModelFile: File,
  private val nemoDir: File,
  private val store: TranscriptStore,
  private val sampleRate: Int = 16_000,
  /** 可选：有已登记声纹时，用声纹识别给说话人贴真实名字；null 则保持匿名。 */
  private val voiceprintAttribution: VoiceprintAttribution? = null,
  /** ASR 全部句子出来后立刻调用，早于声音分离。失败只记日志，不打断后续贴标签。 */
  private val onAsrResult: (suspend (meetingId: String, deltas: List<AsrDelta>) -> Unit)? = null,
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

      val deltas = if (runAsr) {
        val asr = OfflineAsrBatch(xasrOfflineDir, vadModelFile)
        asr.transcribe(pcm, sampleRate) { f, msg ->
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
        val diar = OfflineDiarBatch(nemoDir)
        diar.diarize(pcm, sampleRate) { f, msg ->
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
          runCatching { vp.labelTurns(pcm, sampleRate, turns) }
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
      )
    }
  }

  companion object {
    private const val TAG = "AdaTest"
  }
}
