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
   * 按配置文件中选中的模型创建离线 ASR。
   * 模型列表（id/name/backend/modelDir/requiredFiles）由 [AsrModelCatalog] 提供，
   * 两种模型共用同一套 Silero VAD 切段；显式选择的模型缺少文件时直接报错，避免静默切换模型。
   */
  fun createOffline(
    bundle: ModelBundlePaths,
    model: AsrModelOption,
    preferFake: Boolean = false,
  ): OfflineAsrEngine {
    if (preferFake) {
      Log.w(TAG, "强制使用 FakeOfflineAsrEngine")
      return FakeOfflineAsrEngine()
    }
    val modelDir = model.resolveDir(bundle.rootDir)
    val missing = model.missingFiles(bundle.rootDir)
    check(missing.isEmpty()) {
      "ASR 模型未就绪：${model.name} 缺少 ${missing.joinToString()}（目录 ${modelDir.absolutePath}）"
    }
    val vadModelFile = resolveVadModelFile(bundle)
    check(vadModelFile.isFile) { "缺少 VAD 模型：${vadModelFile.absolutePath}" }
    return when (model.backend) {
      OfflineAsrBackend.XASR -> {
        Log.i(TAG, "使用 SherpaOfflineAsrEngine（${model.name}）: ${modelDir.absolutePath}")
        SherpaOfflineAsrEngine(modelDir, vadModelFile)
      }
      OfflineAsrBackend.FIRE_RED_ASR2_AED -> {
        Log.i(TAG, "使用 FireRedOfflineAsrEngine（${model.name}）: ${modelDir.absolutePath}")
        FireRedOfflineAsrEngine(modelDir, vadModelFile)
      }
    }
  }

  private fun resolveXasrDir(bundle: ModelBundlePaths): File {
    val encoder = bundle.files["xasr-encoder"]
    if (encoder != null) return encoder.parentFile ?: File(bundle.rootDir, "xasr")
    return File(bundle.rootDir, "xasr")
  }

  private fun resolveVadModelFile(bundle: ModelBundlePaths): File {
    return bundle.files["silero-vad"] ?: File(bundle.rootDir, "silero-vad/silero_vad.onnx")
  }
}
