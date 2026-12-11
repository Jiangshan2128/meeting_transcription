package com.example.meetingrecording.data.offline

import android.util.Log
import com.example.meetingrecording.domain.fusion.SpeakerAttribution
import com.example.meetingrecording.domain.fusion.SpeakerRoster
import com.example.meetingrecording.domain.offline.OfflineMeetingPipeline
import com.example.meetingrecording.domain.offline.OfflineMeetingResult
import com.example.meetingrecording.domain.port.TranscriptStore
import com.example.meetingrecording.domain.voiceprint.VoiceprintAttribution
import java.io.File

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
) : OfflineMeetingPipeline {

  override suspend fun transcribe(
    meetingId: String,
    pcm16kMono: FloatArray,
    onProgress: ((Float, String) -> Unit)?,
  ): OfflineMeetingResult {
    val durationSec = pcm16kMono.size / sampleRate.toDouble()
    Log.i(TAG, "离线流水线开始 meeting=$meetingId duration=${"%.1f".format(durationSec)}s")
    onProgress?.invoke(0.02f, "开始转写…")

    val asr = OfflineAsrBatch(xasrOfflineDir, vadModelFile)
    val deltas = asr.transcribe(pcm16kMono, sampleRate) { f, msg ->
      onProgress?.invoke(f.coerceIn(0f, 0.45f), msg)
    }

    val diar = OfflineDiarBatch(nemoDir)
    val turns = diar.diarize(pcm16kMono, sampleRate) { f, msg ->
      onProgress?.invoke(f.coerceIn(0.45f, 0.90f), msg)
    }

    onProgress?.invoke(0.92f, "融合说话人…")
    val roster = SpeakerRoster()
    voiceprintAttribution?.let { vp ->
      onProgress?.invoke(0.915f, "识别说话人声纹…")
      runCatching { vp.labelTurns(pcm16kMono, sampleRate, turns) }
        .onSuccess { labels -> for ((id, name) in labels) roster.rename(id, name) }
        .onFailure { Log.w(TAG, "声纹标注失败，保持匿名: ${it.message}") }
    }
    val fusion = SpeakerAttribution(roster, speakerDelaySec = 0.0)
    fusion.onAudioSec(durationSec)
    fusion.onTurns(turns)
    for (delta in deltas) {
      if (delta.text.isNotBlank()) fusion.onAsrDelta(delta)
    }
    val (utterances, _) = fusion.snapshot()
    val plain = fusion.renderPlainText(utterances)
    val path = runCatching { store.save(meetingId, plain) }.getOrNull()
    onProgress?.invoke(1f, "完成")
    Log.i(
      TAG,
      "离线流水线完成 utt=${utterances.size} turns=${turns.size} path=$path",
    )
    return OfflineMeetingResult(
      meetingId = meetingId,
      utterances = utterances,
      plainText = plain,
      transcriptPath = path,
      audioPath = null,
      durationSec = durationSec,
    )
  }

  companion object {
    private const val TAG = "AdaTest"
  }
}
