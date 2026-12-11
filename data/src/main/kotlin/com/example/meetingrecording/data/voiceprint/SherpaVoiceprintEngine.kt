package com.example.meetingrecording.data.voiceprint

import android.util.Log
import com.example.meetingrecording.domain.port.VoiceprintEngine
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * sherpa-onnx 声纹引擎（CAM++ / ERes2Net 等 speaker-embedding 模型）。
 * 整段音频 → 一条 embedding；模型走 newFromFile（AssetManager 传 null）。
 */
class SherpaVoiceprintEngine(
  private val modelFile: File,
  private val numThreads: Int = 2,
) : VoiceprintEngine {

  @Volatile private var extractor: SpeakerEmbeddingExtractor? = null

  override suspend fun extract(samples: FloatArray, sampleRate: Int): FloatArray =
    withContext(Dispatchers.Default) {
      val ex = ensureNative()
      val stream = ex.createStream()
      try {
        stream.acceptWaveform(samples, sampleRate)
        stream.inputFinished()
        val embedding = ex.compute(stream)
        check(embedding.isNotEmpty()) { "声纹提取结果为空: ${modelFile.name}" }
        embedding
      } finally {
        runCatching { stream.release() }
      }
    }

  private fun ensureNative(): SpeakerEmbeddingExtractor {
    extractor?.let { return it }
    check(modelFile.isFile) { "缺少声纹模型: ${modelFile.absolutePath}" }
    val config = SpeakerEmbeddingExtractorConfig(
      model = modelFile.absolutePath,
      numThreads = numThreads,
      debug = false,
      provider = "cpu",
    )
    val ex = SpeakerEmbeddingExtractor(null, config)
    extractor = ex
    Log.i(TAG, "声纹引擎就绪 dim=${ex.dim()} model=${modelFile.name}")
    return ex
  }

  override fun close() {
    runCatching { extractor?.release() }
    extractor = null
  }

  companion object {
    private const val TAG = "SherpaVoiceprintEngine"

    fun isAvailable(modelFile: File): Boolean = modelFile.isFile
  }
}
