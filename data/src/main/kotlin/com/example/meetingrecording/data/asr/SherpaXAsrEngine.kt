package com.example.meetingrecording.data.asr

import android.util.Log
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.port.AsrEngine
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * sherpa-onnx 流式 X-ASR（Zipformer transducer）。
 * 默认对接 480ms-punct-int8 四件套：encoder / decoder / joiner / tokens。
 *
 * 路径须为设备上的绝对文件路径（filesDir/models/xasr/...），走 newFromFile。
 */
class SherpaXAsrEngine(
  private val encoderFile: File,
  private val decoderFile: File,
  private val joinerFile: File,
  private val tokensFile: File,
  private val numThreads: Int = 2,
  private val modelType: String = "zipformer2",
) : AsrEngine {
  private val _deltas = MutableSharedFlow<AsrDelta>(
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )
  private val closed = AtomicBoolean(false)
  private val executor = Executors.newSingleThreadExecutor { r ->
    Thread(r, "sherpa-xasr").apply { isDaemon = true }
  }

  private var recognizer: OnlineRecognizer? = null
  private var stream: OnlineStream? = null

  /** 当前 OnlineStream 对应的会话音频起点（秒）。endpoint reset 后推进。 */
  private var streamOriginSec = 0.0
  private var fedSec = 0.0
  private var lastPartial = ""

  override suspend fun warmUp() {
    runOnAsrThread {
      ensureNative()
      // 短静音推一遍，触发首次图加载
      val s = stream ?: return@runOnAsrThread
      s.acceptWaveform(FloatArray(1600), 16_000)
      val r = recognizer ?: return@runOnAsrThread
      while (r.isReady(s)) r.decode(s)
      r.reset(s)
      lastPartial = ""
      Log.i(TAG, "SherpaXAsr warm-up done")
    }
  }

  override fun push(chunk: PcmChunk) {
    if (closed.get()) return
    try {
      executor.execute {
        if (closed.get()) return@execute
        val r = recognizer ?: return@execute
        val s = stream ?: return@execute
        val start = fedSec
        val dur = chunk.samples.size / chunk.sampleRate.toDouble()
        fedSec = start + dur
        s.acceptWaveform(chunk.samples, chunk.sampleRate)
        while (r.isReady(s)) {
          r.decode(s)
        }
        val result = r.getResult(s)
        val text = result.text.trim()
        val endpoint = r.isEndpoint(s)
        if (text.isNotEmpty() && text != lastPartial) {
          lastPartial = text
          emitDelta(text, result.timestamps, isFinal = false, segmentEndSec = fedSec)
        }
        if (endpoint) {
          // 尾部静音刷新
          s.acceptWaveform(FloatArray((0.5 * chunk.sampleRate).toInt()), chunk.sampleRate)
          while (r.isReady(s)) r.decode(s)
          val finalResult = r.getResult(s)
          val finalText = finalResult.text.trim()
          if (finalText.isNotEmpty()) {
            emitDelta(finalText, finalResult.timestamps, isFinal = true, segmentEndSec = fedSec)
          }
          r.reset(s)
          streamOriginSec = fedSec
          lastPartial = ""
        }
      }
    } catch (_: RejectedExecutionException) {
      // 已关闭
    }
  }

  override fun deltas(): Flow<AsrDelta> = _deltas.asSharedFlow()

  override suspend fun finish() {
    runOnAsrThread {
      val r = recognizer ?: return@runOnAsrThread
      val s = stream ?: return@runOnAsrThread
      s.acceptWaveform(FloatArray(8000), 16_000)
      while (r.isReady(s)) r.decode(s)
      val finalResult = r.getResult(s)
      val finalText = finalResult.text.trim()
      if (finalText.isNotEmpty()) {
        emitDelta(finalText, finalResult.timestamps, isFinal = true, segmentEndSec = fedSec)
      }
      r.reset(s)
      lastPartial = ""
    }
  }

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    executor.execute {
      runCatching { stream?.release() }
      runCatching { recognizer?.release() }
      stream = null
      recognizer = null
    }
    executor.shutdown()
  }

  private fun ensureNative() {
    if (recognizer != null) return
    listOf(encoderFile, decoderFile, joinerFile, tokensFile).forEach {
      check(it.isFile) { "缺少 X-ASR 模型文件: ${it.absolutePath}" }
    }
    val transducer = OnlineTransducerModelConfig().apply {
      encoder = encoderFile.absolutePath
      decoder = decoderFile.absolutePath
      joiner = joinerFile.absolutePath
    }
    val modelConfig = OnlineModelConfig().apply {
      this.transducer = transducer
      tokens = tokensFile.absolutePath
      numThreads = this@SherpaXAsrEngine.numThreads
      debug = false
      provider = "cpu"
      modelType = this@SherpaXAsrEngine.modelType
    }
    val config = OnlineRecognizerConfig().apply {
      this.modelConfig = modelConfig
      decodingMethod = "greedy_search"
      enableEndpoint = true
    }
    // assetManager=null → native newFromFile（绝对路径）
    val rec = OnlineRecognizer(null, config)
    recognizer = rec
    stream = rec.createStream("")
    streamOriginSec = 0.0
    fedSec = 0.0
    lastPartial = ""
  }

  private fun emitDelta(
    text: String,
    timestamps: FloatArray?,
    isFinal: Boolean,
    segmentEndSec: Double,
  ) {
    val tokenStarts = if (timestamps != null && timestamps.isNotEmpty()) {
      timestamps.map { streamOriginSec + it.toDouble() }
    } else null
    // 起点可用 token 时间；终点用段落音频时间，避免「最后 token 起点」当 end 导致 Fusion 贴不上说话人
    val startSec = tokenStarts?.firstOrNull() ?: streamOriginSec
    val endSec = segmentEndSec.coerceAtLeast(startSec)
    val ok = _deltas.tryEmit(
      AsrDelta(
        text = text,
        startSec = startSec,
        endSec = endSec,
        isFinal = isFinal,
        tokenStartsSec = tokenStarts,
      ),
    )
    Log.i(
      TAG,
      "delta final=$isFinal start=${"%.2f".format(startSec)} end=${"%.2f".format(endSec)} " +
        "emitOk=$ok text=${text.take(32)}",
    )
  }

  private suspend fun runOnAsrThread(block: () -> Unit) = suspendCoroutine { cont ->
    try {
      executor.execute {
        try {
          block()
          cont.resume(Unit)
        } catch (t: Throwable) {
          cont.resumeWithException(t)
        }
      }
    } catch (t: Throwable) {
      cont.resumeWithException(t)
    }
  }

  companion object {
    private const val TAG = "SherpaXAsrEngine"

    fun fromModelDir(xasrDir: File): SherpaXAsrEngine {
      return SherpaXAsrEngine(
        encoderFile = File(xasrDir, "encoder.int8.onnx"),
        decoderFile = File(xasrDir, "decoder.onnx"),
        joinerFile = File(xasrDir, "joiner.int8.onnx"),
        tokensFile = File(xasrDir, "tokens.txt"),
      )
    }

    fun isAvailable(xasrDir: File): Boolean {
      return listOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt")
        .all { File(xasrDir, it).isFile }
    }
  }
}
