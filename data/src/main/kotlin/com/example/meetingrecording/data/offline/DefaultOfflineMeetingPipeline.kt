package com.example.meetingrecording.data.offline

import android.util.Log
import com.example.meetingrecording.domain.fusion.SpeakerAttribution
import com.example.meetingrecording.domain.fusion.SpeakerRoster
import com.example.meetingrecording.domain.offline.OfflineMeetingPipeline
import com.example.meetingrecording.domain.offline.OfflineMeetingResult
import com.example.meetingrecording.domain.port.TranscriptStore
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
