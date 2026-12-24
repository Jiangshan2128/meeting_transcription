package com.example.meetingrecording.asr

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.AsrDelta

/**
 * 离线 ASR 模型缺失时的冒烟实现，明确标注输出不是真实模型结果。
 */
class FakeOfflineAsrEngine : OfflineAsrEngine {
  override suspend fun transcribe(
    pcm: PcmWindowSource,
    sampleRate: Int,
    onProgress: ((Float, String) -> Unit)?,
  ): List<AsrDelta> {
    onProgress?.invoke(0.45f, "ASR 假结果（缺 xasr-offline / silero-vad）")
    return fakeDeltas(pcm.sampleCount, sampleRate)
  }

  override fun close() = Unit

  private fun fakeDeltas(sampleCount: Long, sampleRate: Int): List<AsrDelta> {
    val duration = sampleCount / sampleRate.toDouble()
    if (duration < 0.5) {
      return listOf(
        AsrDelta(
          text = "【假 ASR】录音过短或未找到 xasr-offline / silero-vad。",
          startSec = 0.0,
          endSec = duration.coerceAtLeast(0.1),
          isFinal = true,
        ),
      )
    }
    val phrases = listOf(
      "【假 ASR】请拉取 offline + silero-vad 模型后 adb push。",
      "【假 ASR】脚本：scripts/fetch_xasr_offline_models.ps1、fetch_silero_vad.ps1。",
      "【假 ASR】离线流水线冒烟（非模型输出）。",
    )
    val step = (duration / phrases.size).coerceAtLeast(1.0)
    return phrases.mapIndexed { index, text ->
      val start = index * step
      val end = minOf(duration, (index + 1) * step)
      AsrDelta(text = text, startSec = start, endSec = end, isFinal = true)
    }
  }
}
