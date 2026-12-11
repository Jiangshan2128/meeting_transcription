package com.example.meetingrecording.data.offline.asr

import android.util.Log
import com.example.meetingrecording.domain.model.AsrDelta
import com.k2fsa.sherpa.onnx.FeatureConfig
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
 * 对齐 HJ01 [FileAsrSession] 流程；与流式 [com.example.meetingrecording.data.asr.SherpaXAsrEngine] 完全分离。
 *
 * 长音频直接丢 Offline Zipformer 易触发 ORT Reshape，必须先 VAD 切短段。
 */
class SherpaVadOfflineAsr(
  private val offlineDir: File,
  private val vadModelFile: File,
  private val sampleRate: Int = 16_000,
  private val numThreads: Int = 2,
  private val minSegmentSeconds: Float = 0.1f,
) {
  fun transcribe(
    pcm: FloatArray,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<AsrDelta> {
    check(isAvailable(offlineDir, vadModelFile)) {
      "缺少 offline ASR 或 VAD 模型：offline=${offlineDir.absolutePath} vad=${vadModelFile.absolutePath}"
    }
    onProgress?.invoke(0.05f, "加载 Offline ASR + VAD…")
    val recognizer = createOfflineRecognizer()
    val vad = createVad()
    return try {
      onProgress?.invoke(0.10f, "VAD 分段中…")
      val segments = collectSpeechSegments(vad, pcm, sampleRate)
      Log.i(TAG, "VAD 分段完成 count=${segments.size} pcm=${pcm.size}")
      if (segments.isEmpty()) {
        onProgress?.invoke(0.45f, "VAD 未检测到有效语音")
        return emptyList()
      }
      onProgress?.invoke(0.15f, "Offline ASR 解码 ${segments.size} 段…")
      val deltas = ArrayList<AsrDelta>(segments.size)
      for ((index, seg) in segments.withIndex()) {
        val text = recognizeSegment(recognizer, seg.samples, sampleRate)
        if (text.isNotEmpty()) {
          val tokenStarts = seg.tokenStartsSec(text)
          deltas += AsrDelta(
            text = text,
            startSec = seg.startSec,
            endSec = seg.endSec,
            isFinal = true,
            tokenStartsSec = tokenStarts,
          )
          Log.i(
            TAG,
            "seg#$index [${"%.2f".format(seg.startSec)}-${"%.2f".format(seg.endSec)}] " +
              "text=${text.take(40)}",
          )
        }
        if (index % 2 == 0 || index == segments.lastIndex) {
          val frac = (index + 1).toFloat() / segments.size
          onProgress?.invoke(0.15f + 0.30f * frac, "Offline ASR ${index + 1}/${segments.size}")
        }
      }
      onProgress?.invoke(0.45f, "ASR 完成（${deltas.size} 句）")
      deltas
    } finally {
      runCatching { vad.release() }
      runCatching { recognizer.release() }
    }
  }

  private fun createOfflineRecognizer(): OfflineRecognizer {
    val transducer = OfflineTransducerModelConfig().apply {
      encoder = File(offlineDir, ENCODER).absolutePath
      decoder = File(offlineDir, DECODER).absolutePath
      joiner = File(offlineDir, JOINER).absolutePath
    }
    val modelConfig = OfflineModelConfig().apply {
      this.transducer = transducer
      tokens = File(offlineDir, TOKENS).absolutePath
      numThreads = this@SherpaVadOfflineAsr.numThreads
      debug = false
      provider = "cpu"
      modelType = "transducer"
    }
    val config = OfflineRecognizerConfig().apply {
      featConfig = FeatureConfig(sampleRate = sampleRate, featureDim = 80)
      this.modelConfig = modelConfig
    }
    // assetManager=null → newFromFile
    return OfflineRecognizer(null, config)
  }

  private fun createVad(): Vad {
    val silero = SileroVadModelConfig().apply {
      model = vadModelFile.absolutePath
      threshold = 0.5f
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

  private fun collectSpeechSegments(
    vad: Vad,
    samples: FloatArray,
    sampleRate: Int,
  ): List<TimedSegment> {
    val windowSize = vad.config.sileroVadModelConfig.windowSize
    require(windowSize > 0) { "VAD windowSize 必须 > 0" }
    val out = ArrayList<TimedSegment>()
    fun drain() {
      while (!vad.empty()) {
        val segment = vad.front()
        if (isUsableSegment(segment.samples.size, sampleRate, minSegmentSeconds)) {
          val startSec = segment.start / sampleRate.toDouble()
          val endSec = (segment.start + segment.samples.size) / sampleRate.toDouble()
          out += TimedSegment(startSec, endSec, segment.samples)
        }
        vad.pop()
      }
    }
    var offset = 0
    while (offset + windowSize <= samples.size) {
      vad.acceptWaveform(samples.copyOfRange(offset, offset + windowSize))
      drain()
      offset += windowSize
    }
    // 官方 VAD+ASR：尾窗不足时补零再 flush
    if (offset < samples.size) {
      val padded = FloatArray(windowSize)
      System.arraycopy(samples, offset, padded, 0, samples.size - offset)
      vad.acceptWaveform(padded)
      drain()
    }
    vad.flush()
    drain()
    return out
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
      recognizer.getResult(stream).text.trim()
    } finally {
      stream.release()
    }
  }

  private data class TimedSegment(
    val startSec: Double,
    val endSec: Double,
    val samples: FloatArray,
  ) {
    /** 无 token 时间时按段长均分，便于 Fusion 贴说话人。 */
    fun tokenStartsSec(text: String): List<Double>? {
      val cps = text.codePointCount(0, text.length)
      if (cps <= 0) return null
      val dur = (endSec - startSec).coerceAtLeast(1e-3)
      val step = dur / cps
      return (0 until cps).map { startSec + it * step }
    }
  }

  companion object {
    private const val TAG = "AdaTest"
    const val ENCODER = "encoder-epoch-99-avg-1.int8.onnx"
    const val DECODER = "decoder-epoch-99-avg-1.onnx"
    const val JOINER = "joiner-epoch-99-avg-1.int8.onnx"
    const val TOKENS = "tokens.txt"
    const val VAD_MODEL = "silero_vad.onnx"

    fun isAvailable(offlineDir: File, vadModelFile: File): Boolean {
      return listOf(ENCODER, DECODER, JOINER, TOKENS).all { File(offlineDir, it).isFile } &&
        vadModelFile.isFile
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
