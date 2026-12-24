package com.example.meetingrecording.diar

import android.util.Log
import com.example.meetingrecording.domain.port.ModelBundlePaths
import java.io.File

object DiarEngineFactory {
  private const val TAG = "AdaTest"

  fun createStreaming(bundle: ModelBundlePaths, preferFake: Boolean = false): StreamingDiarizationEngine {
    if (preferFake) {
      Log.w(TAG, "强制 FakeDiarizationEngine")
      return FakeDiarizationEngine()
    }
    val dir = resolveNemoDir(bundle)
    return if (LiteRtNemotronDiarEngine.isAvailable(dir)) {
      Log.i(TAG, "使用 LiteRtNemotronDiarEngine: ${dir.absolutePath}")
      LiteRtNemotronDiarEngine(dir)
    } else {
      Log.w(TAG, "Nemotron 流式模型未就绪（${dir.absolutePath}），回退 FakeDiarizationEngine")
      FakeDiarizationEngine()
    }
  }

  fun createOffline(bundle: ModelBundlePaths, preferFake: Boolean = false): OfflineDiarizationEngine {
    if (preferFake) {
      Log.w(TAG, "强制 FakeOfflineDiarizationEngine")
      return FakeOfflineDiarizationEngine()
    }
    val dir = resolveNemoDir(bundle)
    val available =
      OfflineDiarBatch.isOfflineEncoderAvailable(dir) || OfflineDiarBatch.isLowLatencyAvailable(dir)
    return if (available) {
      Log.i(TAG, "使用 NemotronOfflineDiarEngine: ${dir.absolutePath}")
      NemotronOfflineDiarEngine(dir)
    } else {
      Log.w(TAG, "Nemotron 离线模型未就绪（${dir.absolutePath}），回退 FakeOfflineDiarizationEngine")
      FakeOfflineDiarizationEngine()
    }
  }

  private fun resolveNemoDir(bundle: ModelBundlePaths): File {
    val frontend = bundle.files["nemo-frontend"]
    if (frontend != null) return frontend.parentFile ?: File(bundle.rootDir, "nemotron")
    return File(bundle.rootDir, "nemotron")
  }
}
