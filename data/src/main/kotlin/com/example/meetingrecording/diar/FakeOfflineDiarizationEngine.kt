package com.example.meetingrecording.diar

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.SpeakerTurn

/**
 * 离线 Diar 模型缺失时的冒烟实现：每 3 秒交替一个说话人，不访问模型文件。
 */
class FakeOfflineDiarizationEngine : OfflineDiarizationEngine {
  override suspend fun diarize(
    pcm: PcmWindowSource,
    sampleRate: Int,
    onProgress: ((Float, String) -> Unit)?,
  ): List<SpeakerTurn> {
    onProgress?.invoke(0.90f, "Diar 假结果")
    val duration = pcm.sampleCount / sampleRate.toDouble()
    if (duration <= 0) return emptyList()
    val turns = ArrayList<SpeakerTurn>()
    var t = 0.0
    var speaker = 0
    while (t < duration) {
      val end = minOf(duration, t + 3.0)
      turns += SpeakerTurn(speakerId = speaker, startSec = t, endSec = end)
      t = end
      speaker = 1 - speaker
    }
    return turns
  }

  override fun close() = Unit
}
