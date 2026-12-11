package com.example.meetingrecording.data.diar

import android.util.Log
import com.example.meetingrecording.data.diar.nemotron.LiteRtGraphs
import com.example.meetingrecording.data.diar.nemotron.MelFrontend
import com.example.meetingrecording.data.diar.nemotron.Nemotron3Diarizer
import com.example.meetingrecording.data.diar.nemotron.StreamConfig
import com.example.meetingrecording.data.litert.LiteRtInferenceOwner
import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.DiarizationEngine
import com.google.ai.edge.litert.Environment
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LiteRT Nemotron-3 Sortformer 流式说话人分离。
 * 所有 CompiledModel 调用经 [owner] 单线程执行。
 */
class LiteRtNemotronDiarEngine(
  private val modelsDir: File,
  private val owner: LiteRtInferenceOwner = LiteRtInferenceOwner("litert-nemotron"),
  private val threshold: Float = 0.5f,
) : DiarizationEngine {
  private val _turns = MutableSharedFlow<List<SpeakerTurn>>(
    extraBufferCapacity = 8,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )
  private val closed = AtomicBoolean(false)

  private var env: Environment? = null
  private var graphs: LiteRtGraphs? = null
  private var diarizer: Nemotron3Diarizer? = null
  private val allLogits = ArrayList<Float>()
  private var totalFrames = 0
  private var lastRunReadMs = 0.0

  override suspend fun warmUp() {
    owner.runOnOwner {
      ensureLoaded()
      val t0 = System.nanoTime()
      graphs!!.warmUp()
      lastRunReadMs = (System.nanoTime() - t0) / 1e6
      Log.i(
        TAG,
        "模型预热成功 run+read=${"%.1f".format(lastRunReadMs)}ms accel=${graphs!!.usedAccelerator} " +
          "dir=${modelsDir.absolutePath}",
      )
    }
  }

  private var pushedSamples = 0
  private var pushCalls = 0
  private var stepCalls = 0

  override fun push(chunk: PcmChunk) {
    if (closed.get()) return
    // 异步投递到 owner 线程，避免阻塞录音扇出
    owner.executeAsync {
      if (closed.get()) return@executeAsync
      try {
        ensureLoaded()
        pushedSamples += chunk.samples.size
        pushCalls++
        val steps = diarizer!!.push(chunk.samples)
        if (steps.isNotEmpty()) {
          stepCalls++
          for (step in steps) {
            for (v in step.logits) allLogits += v
            totalFrames += step.numFrames
            lastRunReadMs = step.encoderMs + step.frontendMs
            // 模型原始输出：本步 logits 摘要
            logStepOutput(step.index, step.numFrames, step.logits, step.frontendMs, step.encoderMs)
          }
          emitTurns()
        } else if (pushCalls % 50 == 0) {
          Log.i(
            TAG,
            "尚未产出step（仍在攒音频） pushCalls=$pushCalls samples=$pushedSamples " +
              "(~${"%.2f".format(pushedSamples / 16000.0)}s)",
          )
        }
      } catch (t: Throwable) {
        Log.e(TAG, "push failed", t)
      }
    }
  }

  override fun turns(): Flow<List<SpeakerTurn>> = _turns.asSharedFlow()

  override suspend fun finish() {
    owner.runOnOwner {
      if (closed.get()) return@runOnOwner
      val d = diarizer ?: return@runOnOwner
      val steps = d.finish()
      for (step in steps) {
        for (v in step.logits) allLogits += v
        totalFrames += step.numFrames
      }
      emitTurns()
    }
  }

  override fun close() {
    if (!closed.compareAndSet(false, true)) return
    owner.closeWithCleanup {
      runCatching { graphs?.close() }
      graphs = null
      diarizer = null
      runCatching { env?.close() }
      env = null
    }
  }

  private fun ensureLoaded() {
    if (diarizer != null) return
    Log.i(TAG, "开始加载 Diar 模型 dir=${modelsDir.absolutePath}")
    val required = listOf(
      LiteRtGraphs.FRONTEND,
      LiteRtGraphs.ENCODER,
      "frontend_mel128_257.bin",
      "hann400.bin",
      "silence_embeds.bin",
    )
    for (name in required) {
      val f = File(modelsDir, name)
      check(f.isFile) { "缺少模型文件: ${f.absolutePath}" }
      Log.i(TAG, "  文件就绪 $name size=${f.length()} bytes")
    }
    val melFilters = readFloats(File(modelsDir, "frontend_mel128_257.bin"), MelFrontend.N_MELS * MelFrontend.N_BINS)
    val hann = readFloats(File(modelsDir, "hann400.bin"), MelFrontend.WIN_LENGTH)
    val silence = readFloats(File(modelsDir, "silence_embeds.bin"), Nemotron3Diarizer.HIDDEN)
    val environment = Environment.create()
    env = environment
    val g = LiteRtGraphs(environment, modelsDir)
    graphs = g
    diarizer = Nemotron3Diarizer(g, MelFrontend(melFilters, hann), silence, StreamConfig.LOW_LATENCY)
    Log.i(
      TAG,
      "Diar 模型加载成功 accel=${g.usedAccelerator} " +
        "frontendCompile=${"%.1f".format(g.frontendCompileMs)}ms " +
        "encoderCompile=${"%.1f".format(g.encoderCompileMs)}ms",
    )
  }

  /** 打印单步模型原始 logits，确认「有输出」且数值合理 */
  private fun logStepOutput(
    stepIndex: Int,
    numFrames: Int,
    logits: FloatArray,
    frontendMs: Double,
    encoderMs: Double,
  ) {
    var minV = Float.POSITIVE_INFINITY
    var maxV = Float.NEGATIVE_INFINITY
    var absSum = 0.0
    for (v in logits) {
      if (v < minV) minV = v
      if (v > maxV) maxV = v
      absSum += kotlin.math.abs(v)
    }
    val meanAbs = if (logits.isNotEmpty()) absSum / logits.size else 0.0
    // 首帧 8 个说话人分数（一眼能看出是否全 0）
    val head = buildString {
      val n = minOf(8, logits.size)
      for (i in 0 until n) {
        if (i > 0) append(',')
        append("%.3f".format(logits[i]))
      }
    }
    Log.i(
      TAG,
      "模型step输出 ok step#$stepIndex frames=$numFrames logitsLen=${logits.size} " +
        "min=${"%.3f".format(minV)} max=${"%.3f".format(maxV)} meanAbs=${"%.4f".format(meanAbs)} " +
        "frontendMs=${"%.1f".format(frontendMs)} encoderMs=${"%.1f".format(encoderMs)} " +
        "frame0_logits8=[$head]",
    )
  }

  private fun emitTurns() {
    if (totalFrames <= 0) return
    val logits = allLogits.toFloatArray()
    val segs = Nemotron3Diarizer.segments(logits, totalFrames, threshold)
    val hopSec = MelFrontend.HOP / MelFrontend.SAMPLE_RATE.toDouble() // 0.01 s
    val turns = segs.map { arr ->
      SpeakerTurn(
        speakerId = arr[2],
        startSec = arr[0] * hopSec,
        endSec = arr[1] * hopSec,
        confidence = 1f,
      )
    }
    val emitted = _turns.tryEmit(turns)
    var maxP = 0f
    val n = minOf(logits.size, totalFrames * 8)
    var i = 0
    while (i < n) {
      val p = 1f / (1f + kotlin.math.exp(-logits[i]))
      if (p > maxP) maxP = p
      i++
    }
    // 整理后的业务输出：完整 turn 列表（过多时截断）
    val turnsPreview = turns.take(12).joinToString("; ") {
      "sp${it.speakerId}[${"%.2f".format(it.startSec)}-${"%.2f".format(it.endSec)}]"
    }.ifEmpty { "（无活跃段，可能静音或阈值过高）" }
    val more = if (turns.size > 12) " ...共${turns.size}段" else ""
    Log.i(
      TAG,
      "Diar业务输出 emitOk=$emitted frames=$totalFrames segs=${segs.size} turns=${turns.size} " +
        "maxP=${"%.3f".format(maxP)} thr=$threshold run+read=${"%.1f".format(lastRunReadMs)}ms " +
        "turns=[$turnsPreview$more]",
    )
  }

  companion object {
    private const val TAG = "AdaTest"

    fun isAvailable(dir: File): Boolean {
      return listOf(
        LiteRtGraphs.FRONTEND,
        LiteRtGraphs.ENCODER,
        "frontend_mel128_257.bin",
        "hann400.bin",
        "silence_embeds.bin",
      ).all { File(dir, it).isFile }
    }

    fun readFloats(file: File, expected: Int): FloatArray {
      check(file.isFile) { "缺少 ${file.absolutePath}" }
      val bytes = file.readBytes()
      check(bytes.size == expected * 4) { "${file.name}: want ${expected * 4} bytes, got ${bytes.size}" }
      val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
      val out = FloatArray(expected)
      buf.get(out)
      return out
    }
  }
}
