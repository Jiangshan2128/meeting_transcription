package com.example.meetingrecording.diar

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.SpeakerTurn
import java.io.File

/**
 * LiteRT Nemotron 离线 Diar 适配器。
 * 优先 offline encoder 整文件推理，缺 offline 图时回退 low_latency 批处理。
 */
class NemotronOfflineDiarEngine(
  modelsDir: File,
  threshold: Float = 0.5f,
) : OfflineDiarizationEngine {
  private val batch = OfflineDiarBatch(modelsDir, threshold)

  override suspend fun diarize(
    pcm: PcmWindowSource,
    sampleRate: Int,
    onProgress: ((Float, String) -> Unit)?,
  ): List<SpeakerTurn> = batch.diarize(pcm, sampleRate, onProgress)

  override fun close() = Unit
}
