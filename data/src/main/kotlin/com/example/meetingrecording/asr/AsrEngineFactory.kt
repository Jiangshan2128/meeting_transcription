package com.example.meetingrecording.asr

import android.util.Log
import com.example.meetingrecording.domain.port.ModelBundlePaths
import java.io.File

object AsrEngineFactory {
  private const val TAG = "AsrEngineFactory"

  /**
   * 流式 ASR：`models/xasr` 四件套齐全时用 Sherpa X-ASR，否则回退假引擎（便于无模型冒烟）。
   */
  fun createStreaming(bundle: ModelBundlePaths, preferFake: Boolean = false): StreamingAsrEngine {
    if (preferFake) {
      Log.w(TAG, "强制使用 FakeAsrEngine")
      return FakeAsrEngine()
    }
    val xasrDir = resolveXasrDir(bundle)
    return if (SherpaXAsrEngine.isAvailable(xasrDir)) {
      Log.i(TAG, "使用 SherpaXAsrEngine: ${xasrDir.absolutePath}")
      SherpaXAsrEngine.fromModelDir(xasrDir)
    } else {
      Log.w(TAG, "X-ASR 模型未就绪（${xasrDir.absolutePath}），回退 FakeAsrEngine")
      FakeAsrEngine()
    }
  }

  /**
   * 离线 ASR：offline 模型 + Silero VAD 齐全时用 [SherpaOfflineAsrEngine]，否则回退假引擎。
   */
  fun createOffline(bundle: ModelBundlePaths, preferFake: Boolean = false): OfflineAsrEngine {
    if (preferFake) {
      Log.w(TAG, "强制使用 FakeOfflineAsrEngine")
      return FakeOfflineAsrEngine()
    }
    val offlineDir = resolveXasrOfflineDir(bundle)
    val vadModelFile = resolveVadModelFile(bundle)
    return if (SherpaVadOfflineAsr.isAvailable(offlineDir, vadModelFile)) {
      Log.i(TAG, "使用 SherpaOfflineAsrEngine: ${offlineDir.absolutePath}")
      SherpaOfflineAsrEngine(offlineDir, vadModelFile)
    } else {
      Log.w(
        TAG,
        "离线 ASR 模型未就绪（offline=${offlineDir.absolutePath} vad=${vadModelFile.absolutePath}），" +
          "回退 FakeOfflineAsrEngine",
      )
      FakeOfflineAsrEngine()
    }
  }

  private fun resolveXasrDir(bundle: ModelBundlePaths): File {
    val encoder = bundle.files["xasr-encoder"]
    if (encoder != null) return encoder.parentFile ?: File(bundle.rootDir, "xasr")
    return File(bundle.rootDir, "xasr")
  }

  /** 离线非流式 X-ASR（VAD 切段后用）。 */
  private fun resolveXasrOfflineDir(bundle: ModelBundlePaths): File {
    val encoder = bundle.files["xasr-offline-encoder"]
    if (encoder != null) return encoder.parentFile ?: File(bundle.rootDir, "xasr-offline")
    return File(bundle.rootDir, "xasr-offline")
  }

  private fun resolveVadModelFile(bundle: ModelBundlePaths): File {
    return bundle.files["silero-vad"] ?: File(bundle.rootDir, "silero-vad/silero_vad.onnx")
  }
}
