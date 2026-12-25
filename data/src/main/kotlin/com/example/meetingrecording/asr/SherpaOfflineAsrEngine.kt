package com.example.meetingrecording.asr

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.AsrDelta
import java.io.File

/**
 * sherpa-onnx 离线 ASR 适配器：Silero VAD 切段 + OfflineRecognizer。
 * 模型路径等配置留在本实现内，流水线只依赖 [OfflineAsrEngine]。
 */
class SherpaOfflineAsrEngine(
  private val offlineDir: File,
  private val vadModelFile: File,
  private val numThreads: Int = 2,
) : OfflineAsrEngine {
  override suspend fun transcribe(
    pcm: PcmWindowSource,
    sampleRate: Int,
    onProgress: ((Float, String) -> Unit)?,
  ): List<AsrDelta> {
    return SherpaVadOfflineAsr(
      modelDir = offlineDir,
      vadModelFile = vadModelFile,
      model = SherpaOfflineAsrModel.XASR,
      sampleRate = sampleRate,
      numThreads = numThreads,
    ).transcribe(pcm, onProgress)
  }

  override fun close() = Unit
}
