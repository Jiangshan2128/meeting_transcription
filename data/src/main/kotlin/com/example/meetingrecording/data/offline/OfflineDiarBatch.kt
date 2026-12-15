package com.example.meetingrecording.data.offline

import android.util.Log
import com.example.meetingrecording.data.diar.LiteRtNemotronDiarEngine
import com.example.meetingrecording.data.diar.nemotron.LiteRtGraphs
import com.example.meetingrecording.data.diar.nemotron.MelFrontend
import com.example.meetingrecording.data.diar.nemotron.Nemotron3Diarizer
import com.example.meetingrecording.data.diar.nemotron.Step
import com.example.meetingrecording.data.diar.nemotron.StreamConfig
import com.example.meetingrecording.data.litert.LiteRtInferenceOwner
import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.PcmWindowSource
import com.google.ai.edge.litert.Environment
import java.io.File

/**
 * 离线 Diar 批处理：PCM 窗口源 → SpeakerTurn。
 * 优先 [LiteRtGraphs.ENCODER_OFFLINE] + [StreamConfig.OFFLINE] + [Nemotron3Diarizer.runFile]；
 * 若缺 offline 图则回退 low_latency 的 push+finish（与流式引擎解耦，仍不走 SharedFlow）。
 */
class OfflineDiarBatch(
  private val modelsDir: File,
  private val threshold: Float = 0.5f,
) {
  suspend fun diarize(
    pcm: PcmWindowSource,
    sampleRate: Int = 16_000,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<SpeakerTurn> {
    val durationSec = pcm.sampleCount / sampleRate.toDouble()
    val mode = resolveMode(modelsDir)
    if (mode == null) {
      Log.w(TAG, "离线 Diar 回退假 turns（缺模型） dir=${modelsDir.absolutePath}")
      onProgress?.invoke(0.90f, "Diar 假结果")
      return fakeTurns(durationSec)
    }
    Log.i(
      TAG,
      "离线 Diar 开始 mode=${mode.name} samples=${pcm.sampleCount} (~${"%.1f".format(durationSec)}s) " +
        "encoder=${mode.encoderFile}",
    )
    onProgress?.invoke(0.48f, "Diar 编译 ${mode.name} 模型…")

    val owner = LiteRtInferenceOwner("offline-diar")
    var env: Environment? = null
    var graphs: LiteRtGraphs? = null
    return try {
      owner.runOnOwner {
        onProgress?.invoke(0.50f, "Diar 编译 frontend + ${mode.name} encoder…")
        val environment = Environment.create()
        env = environment
        val g = LiteRtGraphs(
          environment,
          modelsDir,
          encoderFile = mode.encoderFile,
        )
        graphs = g
        onProgress?.invoke(
          0.55f,
          "Diar 编译完成 ${"%.0f".format(g.frontendCompileMs + g.encoderCompileMs)}ms · ${g.usedAccelerator}",
        )
        val melFilters = LiteRtNemotronDiarEngine.readFloats(
          File(modelsDir, "frontend_mel128_257.bin"),
          MelFrontend.N_MELS * MelFrontend.N_BINS,
        )
        val hann = LiteRtNemotronDiarEngine.readFloats(
          File(modelsDir, "hann400.bin"),
          MelFrontend.WIN_LENGTH,
        )
        val silence = LiteRtNemotronDiarEngine.readFloats(
          File(modelsDir, "silence_embeds.bin"),
          Nemotron3Diarizer.HIDDEN,
        )
        val diarizer = Nemotron3Diarizer(
          g,
          MelFrontend(melFilters, hann, retainFrames = mode.streamConfig.retainMelFrames),
          silence,
          mode.streamConfig,
        )
        onProgress?.invoke(0.58f, "Diar 预热中…")
        val t0 = System.nanoTime()
        g.warmUp(mode.streamConfig)
        Log.i(
          TAG,
          "离线 Diar 预热完成 ${"%.0f".format((System.nanoTime() - t0) / 1e6)}ms " +
            "accel=${g.usedAccelerator} mode=${mode.name}",
        )

        val tInfer0 = System.nanoTime()
        val steps = ArrayList<Step>()
        var totalFrames = 0
        if (mode.useRunFile) {
          onProgress?.invoke(0.62f, "Diar offline runFile（按块读，步数少但单步重）…")
          val fileSteps = diarizer.runFile(pcm)
          for ((idx, step) in fileSteps.withIndex()) {
            steps += step
            totalFrames += step.numFrames
            val frac = (idx + 1).toFloat() / fileSteps.size.coerceAtLeast(1)
            onProgress?.invoke(
              0.62f + 0.26f * frac,
              "Diar offline 步 ${idx + 1}/${fileSteps.size} frames=$totalFrames",
            )
            Log.i(
              TAG,
              "offline step#$idx frames=${step.numFrames} " +
                "frontendMs=${"%.0f".format(step.frontendMs)} encoderMs=${"%.0f".format(step.encoderMs)}",
            )
          }
        } else {
          onProgress?.invoke(0.60f, "Diar low_latency 批推送（缺 offline 图）…")
          val chunk = sampleRate / 10
          val totalSamples = pcm.sampleCount
          var offset = 0L
          var i = 0
          val total = ((totalSamples + chunk - 1) / chunk).coerceAtLeast(1L)
          val buf = FloatArray(chunk)
          while (offset < totalSamples) {
            val n = minOf(chunk.toLong(), totalSamples - offset).toInt()
            pcm.read(offset, buf)
            for (step in diarizer.push(buf, 0, n)) {
              steps += step
              totalFrames += step.numFrames
            }
            offset += n
            i++
            if (i % 10 == 0 || offset >= totalSamples) {
              val frac = offset.toDouble() / totalSamples.coerceAtLeast(1L)
              onProgress?.invoke(0.60f + 0.28f * frac.toFloat(), "Diar 批推送 ${"%.0f".format(frac * 100)}%")
            }
          }
          for (step in diarizer.finish()) {
            steps += step
            totalFrames += step.numFrames
          }
        }

        if (totalFrames <= 0) {
          Log.w(TAG, "离线 Diar 无帧输出")
          return@runOnOwner emptyList()
        }
        // One contiguous native buffer (4 bytes per logit) instead of an ArrayList<Float> (boxed, then copied again).
        val logitCount = totalFrames * Nemotron3Diarizer.NUM_SPEAKERS
        check(steps.sumOf { it.logits.size } == logitCount) {
          "logits ${steps.sumOf { it.logits.size }} != frames $totalFrames x ${Nemotron3Diarizer.NUM_SPEAKERS}"
        }
        val logits = FloatArray(logitCount)
        var logitOffset = 0
        for (step in steps) {
          step.logits.copyInto(logits, logitOffset)
          logitOffset += step.logits.size
        }
        steps.clear() // drop the per-step copies before segmentation
        val segs = Nemotron3Diarizer.segments(logits, totalFrames, threshold)
        val hopSec = MelFrontend.HOP / MelFrontend.SAMPLE_RATE.toDouble()
        val turns = segs.map { arr ->
          SpeakerTurn(
            speakerId = arr[2],
            startSec = arr[0] * hopSec,
            endSec = arr[1] * hopSec,
            confidence = 1f,
          )
        }
        val totalMs = (System.nanoTime() - tInfer0) / 1e6
        val speakerIds = turns.map { it.speakerId }.toSortedSet()
        val turnsPreview = turns.take(16).joinToString("; ") {
          "sp${it.speakerId}[${"%.2f".format(it.startSec)}-${"%.2f".format(it.endSec)}]"
        }
        val more = if (turns.size > 16) " ...共${turns.size}段" else ""
        Log.i(
          TAG,
          "离线 Diar 完成 mode=${mode.name} frames=$totalFrames turns=${turns.size} " +
            "uniqueSpeakers=${speakerIds.size} ids=$speakerIds " +
            "inferMs=${"%.0f".format(totalMs)} rtf=${"%.2f".format(totalMs / 1000.0 / durationSec.coerceAtLeast(1e-3))}x " +
            "turns=[$turnsPreview$more]",
        )
        onProgress?.invoke(0.90f, "Diar 完成（${turns.size} 段 · ${speakerIds.size} 人 · ${mode.name}）")
        turns
      }
    } finally {
      owner.closeWithCleanup {
        runCatching { graphs?.close() }
        runCatching { env?.close() }
      }
    }
  }

  private fun fakeTurns(duration: Double): List<SpeakerTurn> {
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

  private data class Mode(
    val name: String,
    val encoderFile: String,
    val streamConfig: StreamConfig,
    val useRunFile: Boolean,
  )

  companion object {
    private const val TAG = "AdaTest"

    private val SHARED_BINS = listOf(
      LiteRtGraphs.FRONTEND,
      "frontend_mel128_257.bin",
      "hann400.bin",
      "silence_embeds.bin",
    )

    fun isOfflineEncoderAvailable(dir: File): Boolean {
      return SHARED_BINS.all { File(dir, it).isFile } &&
        File(dir, LiteRtGraphs.ENCODER_OFFLINE).isFile
    }

    fun isLowLatencyAvailable(dir: File): Boolean {
      return SHARED_BINS.all { File(dir, it).isFile } &&
        File(dir, LiteRtGraphs.ENCODER_LOW_LATENCY).isFile
    }

    private fun resolveMode(dir: File): Mode? {
      if (isOfflineEncoderAvailable(dir)) {
        return Mode(
          name = "offline",
          encoderFile = LiteRtGraphs.ENCODER_OFFLINE,
          streamConfig = StreamConfig.OFFLINE,
          useRunFile = true,
        )
      }
      if (isLowLatencyAvailable(dir)) {
        Log.w(TAG, "缺 ${LiteRtGraphs.ENCODER_OFFLINE}，离线 Diar 回退 low_latency 批处理")
        return Mode(
          name = "low_latency-batch",
          encoderFile = LiteRtGraphs.ENCODER_LOW_LATENCY,
          streamConfig = StreamConfig.LOW_LATENCY,
          useRunFile = false,
        )
      }
      return null
    }
  }
}
