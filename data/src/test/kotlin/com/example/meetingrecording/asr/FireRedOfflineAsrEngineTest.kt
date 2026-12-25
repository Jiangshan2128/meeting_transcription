package com.example.meetingrecording.asr

import com.example.meetingrecording.domain.port.ModelBundlePaths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FireRedOfflineAsrEngineTest {

  @Test
  fun requiresEncoderDecoderAndTokens() {
    val dir = Files.createTempDirectory("firered").toFile()
    try {
      assertFalse(FireRedOfflineAsrEngine.isAvailable(dir))
      File(dir, FireRedOfflineAsrEngine.ENCODER).writeText("x")
      File(dir, FireRedOfflineAsrEngine.DECODER).writeText("x")
      assertFalse(FireRedOfflineAsrEngine.isAvailable(dir))
      File(dir, FireRedOfflineAsrEngine.TOKENS).writeText("x")
      assertTrue(FireRedOfflineAsrEngine.isAvailable(dir))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun factoryPrefersFireRedWhenItsModelIsReady() {
    val root = Files.createTempDirectory("models").toFile()
    try {
      val models = File(root, FireRedOfflineAsrEngine.DIR_NAME)
      models.mkdirs()
      val encoder = File(models, FireRedOfflineAsrEngine.ENCODER)
      encoder.writeText("x")
      File(models, FireRedOfflineAsrEngine.DECODER).writeText("x")
      File(models, FireRedOfflineAsrEngine.TOKENS).writeText("x")
      val vad = File(root, "silero-vad/silero_vad.onnx")
      vad.parentFile?.mkdirs()
      vad.writeText("x")
      val bundle = ModelBundlePaths(
        rootDir = root,
        files = mapOf(
          "silero-vad" to vad,
          "fire-red-encoder" to encoder,
        ),
      )
      val option = AsrModelOption(
        id = "fire-red",
        name = "FireRedASR2-AED",
        backend = OfflineAsrBackend.FIRE_RED_ASR2_AED,
        modelDir = FireRedOfflineAsrEngine.DIR_NAME,
        requiredFiles = listOf(
          FireRedOfflineAsrEngine.ENCODER,
          FireRedOfflineAsrEngine.DECODER,
          FireRedOfflineAsrEngine.TOKENS,
        ),
        description = "",
      )

      val engine = AsrEngineFactory.createOffline(bundle, option)
      try {
        assertTrue(engine is FireRedOfflineAsrEngine)
      } finally {
        engine.close()
      }
    } finally {
      root.deleteRecursively()
    }
  }
}
