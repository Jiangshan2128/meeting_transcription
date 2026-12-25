package com.example.meetingrecording.asr

import android.util.Log
import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.AsrDelta
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineFireRedAsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * 离线文件 ASR：Silero VAD 切段 + sherpa OfflineRecognizer 逐段转写。
 * 对齐 HJ01 [FileAsrSession] 流程；与同包的流式 [SherpaXAsrEngine] 完全分离。
 * [model] 决定 OfflineRecognizer 的模型配置，目前支持 X-ASR 与 FireRedASR2-AED。
 *
 * 长音频直接丢 Offline Zipformer 易触发 ORT Reshape，必须先 VAD 切短段。
 * 每切出一句就立刻识别并 `vad.pop()` 释放该句采样，只保留 (startSec, endSec, text)，不先收集全部语音段。
 */
class SherpaVadOfflineAsr(
  private val modelDir: File,
  private val vadModelFile: File,
  private val model: SherpaOfflineAsrModel = SherpaOfflineAsrModel.XASR,
  private val sampleRate: Int = 16_000,
  private val numThreads: Int = 2,
  private val minSegmentSeconds: Float = 0.1f,
) {
  fun transcribe(
    pcm: PcmWindowSource,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<AsrDelta> {
    check(isAvailable(modelDir, vadModelFile, model)) {
      "缺少 offline ASR 或 VAD 模型：model=${model.name} dir=${modelDir.absolutePath} " +
        "vad=${vadModelFile.absolutePath}"
    }
    onProgress?.invoke(0.05f, "加载 Offline ASR + VAD…")
    val recognizer = createOfflineRecognizer()
    val vad = createVad()
    return try {
      val windowSize = vad.config.sileroVadModelConfig.windowSize
      require(windowSize > 0) { "VAD windowSize 必须 > 0" }
      onProgress?.invoke(0.10f, "VAD 分段并识别中…")
      val deltas = ArrayList<AsrDelta>()
      var usableSegments = 0
      var lastProgress = -1f
      val totalSamples = pcm.sampleCount

      fun reportProgress(processed: Long) {
        val frac = if (totalSamples <= 0L) 1f else processed.toFloat() / totalSamples
        if (frac - lastProgress >= 0.02f) {
          lastProgress = frac
          onProgress?.invoke(0.10f + 0.35f * frac, "Offline ASR 识别中 ${"%.0f".format(frac * 100)}%")
        }
      }

      // 对齐 sherpa-onnx vad-with-offline-asr：切出一句就识别，识别完 pop 释放该句采样。
      fun drain() {
        while (!vad.empty()) {
          val segment = vad.front()
          val samples = segment.samples
          if (isUsableSegment(samples.size, sampleRate, minSegmentSeconds)) {
            val startSec = segment.start / sampleRate.toDouble()
            val endSec = (segment.start + samples.size) / sampleRate.toDouble()
            val index = usableSegments++
            val text = recognizeSegment(recognizer, samples, sampleRate)
            if (text.isNotEmpty()) {
              deltas += AsrDelta(
                text = text,
                startSec = startSec,
                endSec = endSec,
                isFinal = true,
                tokenStartsSec = tokenStartsSec(text, startSec, endSec),
              )
              Log.i(
                TAG,
                "seg#$index [${"%.2f".format(startSec)}-${"%.2f".format(endSec)}] " +
                  "text=${text.take(40)}",
              )
            }
          }
          vad.pop()
        }
      }

      val window = FloatArray(windowSize)
      var offset = 0L
      // source.read 会把越界部分补 0，尾窗不足时等价于旧逻辑的补零
      while (offset < totalSamples) {
        pcm.read(offset, window)
        vad.acceptWaveform(window)
        drain()
        offset += windowSize
        reportProgress(minOf(offset, totalSamples))
      }
      vad.flush()
      drain()
      reportProgress(totalSamples)
      Log.i(TAG, "VAD+ASR 完成 segments=$usableSegments deltas=${deltas.size} samples=$totalSamples")
      if (usableSegments == 0) {
        onProgress?.invoke(0.45f, "VAD 未检测到有效语音")
      } else {
        onProgress?.invoke(0.45f, "ASR 完成（${deltas.size} 句）")
      }
      deltas
    } finally {
      runCatching { vad.release() }
      runCatching { recognizer.release() }
    }
  }

  private fun createOfflineRecognizer(): OfflineRecognizer {
    val modelConfig = when (model) {
      SherpaOfflineAsrModel.XASR -> createXasrModelConfig()
      SherpaOfflineAsrModel.FIRE_RED_ASR2_AED -> createFireRedModelConfig()
    }
    val config = OfflineRecognizerConfig().apply {
      featConfig = FeatureConfig(sampleRate = sampleRate, featureDim = 80)
      this.modelConfig = modelConfig
    }
    // assetManager=null → newFromFile
    return OfflineRecognizer(null, config)
  }

  private fun createXasrModelConfig(): OfflineModelConfig {
    val transducer = OfflineTransducerModelConfig().apply {
      encoder = File(modelDir, ENCODER).absolutePath
      decoder = File(modelDir, DECODER).absolutePath
      joiner = File(modelDir, JOINER).absolutePath
    }
    return OfflineModelConfig().apply {
      this.transducer = transducer
      tokens = File(modelDir, TOKENS).absolutePath
      numThreads = this@SherpaVadOfflineAsr.numThreads
      debug = false
      provider = "cpu"
      modelType = "transducer"
    }
  }

  private fun createFireRedModelConfig(): OfflineModelConfig {
    return OfflineModelConfig().apply {
      fireRedAsr = OfflineFireRedAsrModelConfig(
        encoder = File(modelDir, FireRedOfflineAsrEngine.ENCODER).absolutePath,
        decoder = File(modelDir, FireRedOfflineAsrEngine.DECODER).absolutePath,
      )
      tokens = File(modelDir, FireRedOfflineAsrEngine.TOKENS).absolutePath
      numThreads = this@SherpaVadOfflineAsr.numThreads
      debug = false
      provider = "cpu"
    }
  }

  private fun createVad(): Vad {
    val silero = SileroVadModelConfig().apply {
      model = vadModelFile.absolutePath
      threshold = 0.1f
      minSilenceDuration = 0.25f
      minSpeechDuration = 0.25f
      windowSize = 512
      maxSpeechDuration = 5.0f
    }
    val config = VadModelConfig().apply {
      sileroVadModelConfig = silero
      sampleRate = this@SherpaVadOfflineAsr.sampleRate
      numThreads = 1
      provider = "cpu"
      debug = false
    }
    return Vad(null, config)
  }

  private fun recognizeSegment(
    recognizer: OfflineRecognizer,
    samples: FloatArray,
    sampleRate: Int,
  ): String {
    val stream = recognizer.createStream()
    return try {
      stream.acceptWaveform(samples, sampleRate)
      recognizer.decode(stream)
      sanitizeAsrText(recognizer.getResult(stream).text)
    } finally {
      stream.release()
    }
  }

  /** 无 token 时间时按段长均分，便于 Fusion 贴说话人。 */
  private fun tokenStartsSec(text: String, startSec: Double, endSec: Double): List<Double>? {
    val cps = text.codePointCount(0, text.length)
    if (cps <= 0) return null
    val dur = (endSec - startSec).coerceAtLeast(1e-3)
    val step = dur / cps
    return (0 until cps).map { startSec + it * step }
  }

  companion object {
    private const val TAG = "AdaTest"
    const val ENCODER = "encoder-epoch-99-avg-1.int8.onnx"
    const val DECODER = "decoder-epoch-99-avg-1.onnx"
    const val JOINER = "joiner-epoch-99-avg-1.int8.onnx"
    const val TOKENS = "tokens.txt"
    const val VAD_MODEL = "silero_vad.onnx"

    fun isAvailable(
      modelDir: File,
      vadModelFile: File,
      model: SherpaOfflineAsrModel = SherpaOfflineAsrModel.XASR,
    ): Boolean {
      return model.requiredFiles.all { File(modelDir, it).isFile } && vadModelFile.isFile
    }

    fun isUsableSegment(
      sampleCount: Int,
      sampleRate: Int,
      minSeconds: Float = 0.1f,
    ): Boolean {
      if (sampleCount <= 0 || sampleRate <= 0) return false
      return sampleCount >= (sampleRate * minSeconds)
    }
  }
}
