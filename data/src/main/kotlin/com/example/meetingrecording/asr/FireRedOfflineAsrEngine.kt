package com.example.meetingrecording.asr

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.AsrDelta
import java.io.File

/**
 * FireRedASR2-AED 离线 ASR 适配器，接口与 X-ASR 相同（[OfflineAsrEngine]）。
 * 内部复用 Silero VAD 切段，每个语音段交给 sherpa-onnx 的 FireRedASR2-AED
 * OfflineRecognizer；模型三件套由调用方手工放到模型目录。
 *
 * 模型文件：encoder.int8.onnx / decoder.int8.onnx / tokens.txt
 */
class FireRedOfflineAsrEngine(
  private val modelDir: File,
  private val vadModelFile: File,
  private val numThreads: Int = 2,
) : OfflineAsrEngine {
  override suspend fun transcribe(
    pcm: PcmWindowSource,
    sampleRate: Int,
    onProgress: ((Float, String) -> Unit)?,
  ): List<AsrDelta> {
    return SherpaVadOfflineAsr(
      modelDir = modelDir,
      vadModelFile = vadModelFile,
      model = SherpaOfflineAsrModel.FIRE_RED_ASR2_AED,
      sampleRate = sampleRate,
      numThreads = numThreads,
    ).transcribe(pcm, onProgress)
  }

  override fun close() = Unit

  companion object {
    const val DIR_NAME = "fire-red-asr2"
    const val ENCODER = "encoder.int8.onnx"
    const val DECODER = "decoder.int8.onnx"
    const val TOKENS = "tokens.txt"

    fun isAvailable(dir: File): Boolean {
      return listOf(ENCODER, DECODER, TOKENS).all { File(dir, it).isFile }
    }
  }
}
