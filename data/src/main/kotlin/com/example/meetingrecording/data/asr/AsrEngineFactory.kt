package com.example.meetingrecording.data.asr

import android.util.Log
import com.example.meetingrecording.data.fake.FakeAsrEngine
import com.example.meetingrecording.domain.port.AsrEngine
import com.example.meetingrecording.domain.port.ModelBundlePaths
import java.io.File

object AsrEngineFactory {
  private const val TAG = "AsrEngineFactory"

  /**
   * 若 `models/xasr` 四件套齐全则用 Sherpa X-ASR，否则回退假引擎（便于无模型冒烟）。
   */
  fun create(bundle: ModelBundlePaths, preferFake: Boolean = false): AsrEngine {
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

  fun resolveXasrDir(bundle: ModelBundlePaths): File {
    val encoder = bundle.files["xasr-encoder"]
    if (encoder != null) return encoder.parentFile ?: File(bundle.rootDir, "xasr")
    return File(bundle.rootDir, "xasr")
  }

  /** 离线非流式 X-ASR（VAD 切段后用）。 */
  fun resolveXasrOfflineDir(bundle: ModelBundlePaths): File {
    val encoder = bundle.files["xasr-offline-encoder"]
    if (encoder != null) return encoder.parentFile ?: File(bundle.rootDir, "xasr-offline")
    return File(bundle.rootDir, "xasr-offline")
  }

  fun resolveVadModelFile(bundle: ModelBundlePaths): File {
    return bundle.files["silero-vad"] ?: File(bundle.rootDir, "silero-vad/silero_vad.onnx")
  }
}
