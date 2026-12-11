package com.example.meetingrecording.data.diar

import android.util.Log
import com.example.meetingrecording.data.fake.FakeDiarizationEngine
import com.example.meetingrecording.domain.port.DiarizationEngine
import com.example.meetingrecording.domain.port.ModelBundlePaths
import java.io.File

object DiarEngineFactory {
  private const val TAG = "AdaTest"

  fun create(bundle: ModelBundlePaths, preferFake: Boolean = false): DiarizationEngine {
    if (preferFake) {
      Log.w(TAG, "强制 FakeDiarizationEngine")
      return FakeDiarizationEngine()
    }
    val dir = resolveNemoDir(bundle)
    return if (LiteRtNemotronDiarEngine.isAvailable(dir)) {
      Log.i(TAG, "使用 LiteRtNemotronDiarEngine: ${dir.absolutePath}")
      LiteRtNemotronDiarEngine(dir)
    } else {
      Log.w(TAG, "Nemotron 模型未就绪（${dir.absolutePath}），回退 FakeDiarizationEngine")
      FakeDiarizationEngine()
    }
  }

  fun resolveNemoDir(bundle: ModelBundlePaths): File {
    val frontend = bundle.files["nemo-frontend"]
    if (frontend != null) return frontend.parentFile ?: File(bundle.rootDir, "nemotron")
    return File(bundle.rootDir, "nemotron")
  }
}
