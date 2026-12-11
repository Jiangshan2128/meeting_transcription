package com.example.meetingrecording.data.voiceprint

import android.util.Log
import com.example.meetingrecording.domain.port.ModelBundlePaths
import com.example.meetingrecording.domain.port.VoiceprintEngine
import java.io.File

/**
 * 声纹引擎工厂：模型就绪用 SherpaVoiceprintEngine，否则回退假引擎。
 * 与 Asr/Diar 工厂同构，便于后续替换其它声纹模型（只需换 create 里的实现）。
 */
object VoiceprintEngineFactory {
  private const val TAG = "VoiceprintEngineFactory"
  private const val MODEL_FILENAME = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"

  fun create(bundle: ModelBundlePaths, preferFake: Boolean = false): VoiceprintEngine {
    if (preferFake) {
      Log.w(TAG, "强制 FakeVoiceprintEngine")
      return FakeVoiceprintEngine()
    }
    val file = resolveModelFile(bundle)
    return if (SherpaVoiceprintEngine.isAvailable(file)) {
      Log.i(TAG, "使用 SherpaVoiceprintEngine: ${file.absolutePath}")
      SherpaVoiceprintEngine(file)
    } else {
      Log.w(TAG, "声纹模型未就绪（${file.absolutePath}），回退 FakeVoiceprintEngine")
      FakeVoiceprintEngine()
    }
  }

  fun resolveModelFile(bundle: ModelBundlePaths): File {
    return bundle.files["voiceprint-campplus"]
      ?: File(bundle.rootDir, "voiceprint/$MODEL_FILENAME")
  }
}
