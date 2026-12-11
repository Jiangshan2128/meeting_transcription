package com.example.meetingrecording.data.diar.nemotron

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import com.google.android.gms.common.util.CollectionUtils.listOf
import java.io.File

/**
 * Nemotron-3 Diarization 双图（frontend + encoder）。
 * [encoderFile] 可选 low_latency（流式）或 offline（整文件）；二者 T 不同，须与 [StreamConfig] 匹配。
 *
 * 必须在 [LiteRtInferenceOwner] 同一线程上 create/run/close。
 */
class LiteRtGraphs(
  private val env: Environment,
  private val modelsDir: File,
  private val frontendFile: String = FRONTEND,
  private val encoderFile: String = ENCODER_LOW_LATENCY,
) : Engine {
  private class Graph(val model: CompiledModel, inputs: List<String>, outputs: List<String>) : AutoCloseable {
    val ins: Map<String, TensorBuffer> = inputs.associateWith { model.createInputBuffer(it) }
    val outs: Map<String, TensorBuffer> = outputs.associateWith { model.createOutputBuffer(it) }

    override fun close() {
      ins.values.forEach { it.close() }
      outs.values.forEach { it.close() }
      model.close()
    }
  }

  private var a: Graph
  private var b: Graph
  private var ropeWritten: FloatArray? = null
  var frontendAccel: String = "unknown"
    private set
  var encoderAccel: String = "unknown"
    private set
  val usedAccelerator: String
    get() = "A:$frontendAccel / B:$encoderAccel"
  var frontendCompileMs = 0.0
    private set
  var encoderCompileMs = 0.0
    private set

  init {
    val t0 = System.nanoTime()
    // 官方：frontend FP32；encoder 为 fp16 权重，优先 GPU 默认（FP16）。强制 FP32 在本机约 8s/步，无法实时。
    val front = compile(
      frontendFile,
      listOf("mel"),
      listOf("chunk_embeds"),
      listOf(
        gpuAttempt("GPU-FP32", CompiledModel.GpuOptions.Precision.FP32),
        "GPU-default" to CompiledModel.Options(Accelerator.GPU, Accelerator.CPU),
        "CPU" to CompiledModel.Options(Accelerator.CPU),
      ),
    )
    a = front.first
    frontendAccel = front.second
    frontendCompileMs = (System.nanoTime() - t0) / 1e6

    val t1 = System.nanoTime()
    val enc = compile(
      encoderFile,
      listOf("packed_embeds", "attn_bias", "rope_cos", "rope_sin"),
      listOf("logits"),
      listOf(
        // fp16 权重：GPU 默认精度约 4s/步（仍慢于实时但优于强制 FP32 的 8s 与 CPU 的 11s）
        "GPU-default" to CompiledModel.Options(Accelerator.GPU, Accelerator.CPU),
        gpuAttempt("GPU-FP16-accum", CompiledModel.GpuOptions.Precision.FP16_WITH_FP32_ACCUM),
        gpuAttempt("GPU-FP32", CompiledModel.GpuOptions.Precision.FP32),
        "CPU" to CompiledModel.Options(Accelerator.CPU),
      ),
    )
    b = enc.first
    encoderAccel = enc.second
    encoderCompileMs = (System.nanoTime() - t1) / 1e6
    Log.i(TAG, "compiled frontend=${frontendCompileMs}ms encoder=${encoderCompileMs}ms accel=$usedAccelerator")
  }

  private fun compile(
    file: String,
    inputs: List<String>,
    outputs: List<String>,
    attempts: List<Pair<String, CompiledModel.Options>>,
  ): Pair<Graph, String> {
    val path = File(modelsDir, file)
    check(path.isFile) { "模型不存在: ${path.absolutePath}" }
    var last: Throwable? = null
    for ((label, options) in attempts) {
      try {
        val model = CompiledModel.create(path.absolutePath, options, env)
        Log.i(TAG, "compile ok $file -> $label")
        return Graph(model, inputs, outputs) to label
      } catch (t: Throwable) {
        last = t
        Log.w(TAG, "compile $file with $label failed: ${t.message}")
      }
    }
    throw last ?: IllegalStateException("无法编译 $file")
  }

  private fun gpuAttempt(
    label: String,
    precision: CompiledModel.GpuOptions.Precision,
  ): Pair<String, CompiledModel.Options> {
    val options = CompiledModel.Options(Accelerator.GPU, Accelerator.CPU)
    runCatching {
      options.gpuOptions = CompiledModel.GpuOptions(precision = precision)
    }
    return label to options
  }

  override fun frontend(mel: FloatArray): FloatArray {
    a.ins.getValue("mel").writeFloat(mel)
    a.model.run(a.ins, a.outs)
    return a.outs.getValue("chunk_embeds").readFloat()
  }

  override fun encoder(packed: FloatArray, bias: FloatArray, cos: FloatArray, sin: FloatArray): FloatArray {
    b.ins.getValue("packed_embeds").writeFloat(packed)
    b.ins.getValue("attn_bias").writeFloat(bias)
    if (ropeWritten !== cos) {
      b.ins.getValue("rope_cos").writeFloat(cos)
      b.ins.getValue("rope_sin").writeFloat(sin)
      ropeWritten = cos
    }
    b.model.run(b.ins, b.outs)
    return b.outs.getValue("logits").readFloat()
  }

  /** Warm-up：假 mel → frontend → 打包零输入 encoder；[config] 须与当前 encoder 图一致。 */
  fun warmUp(config: StreamConfig = StreamConfig.LOW_LATENCY) {
    val mel = FloatArray(Nemotron3Diarizer.FRONTEND_FRAMES * MelFrontend.N_MELS)
    val emb = frontend(mel)
    val t = config.maxRows
    val packed = FloatArray(t * Nemotron3Diarizer.HIDDEN)
    emb.copyInto(packed, 0, 0, minOf(emb.size, packed.size))
    val bias = FloatArray(t) { if (it < 13) 0f else config.padBias }
    val (cos, sin) = Nemotron3Diarizer.ropeTables(t)
    encoder(packed, bias, cos, sin)
  }

  override fun close() {
    a.close()
    b.close()
  }

  companion object {
    private const val TAG = "AdaTest"
    const val FRONTEND = "nemotron3_diar_frontend.tflite"
    const val ENCODER_LOW_LATENCY = "nemotron3_diar_encoder_low_latency_fp16.tflite"
    const val ENCODER_OFFLINE = "nemotron3_diar_encoder_offline_fp16.tflite"

    /** 兼容旧引用。 */
    const val ENCODER = ENCODER_LOW_LATENCY
  }
}
