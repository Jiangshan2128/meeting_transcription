package com.example.meetingrecording.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrModelCatalogTest {

  @Test
  fun parsesModelsInConfigOrder() {
    val models = AsrModelCatalog.parse(
      """
      {
        "models": [
          {
            "id": "xasr",
            "name": "X-ASR Offline",
            "backend": "xasr",
            "modelDir": "xasr-offline",
            "requiredFiles": ["encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"],
            "description": "x-asr"
          },
          {
            "id": "fire-red",
            "name": "FireRedASR2-AED",
            "backend": "fire_red_asr2_aed",
            "modelDir": "fire-red-asr2",
            "requiredFiles": ["encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt"]
          }
        ]
      }
      """.trimIndent(),
    )

    assertEquals(listOf("xasr", "fire-red"), models.map { it.id })
    assertEquals(OfflineAsrBackend.XASR, models[0].backend)
    assertEquals(4, models[0].requiredFiles.size)
    assertEquals(OfflineAsrBackend.FIRE_RED_ASR2_AED, models[1].backend)
    assertEquals("fire-red-asr2", models[1].modelDir)
    assertEquals("", models[1].description)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsDuplicateIds() {
    AsrModelCatalog.parse(
      """
      {
        "models": [
          {"id": "a", "name": "A", "backend": "xasr", "modelDir": "a", "requiredFiles": ["f"]},
          {"id": "a", "name": "B", "backend": "xasr", "modelDir": "b", "requiredFiles": ["f"]}
        ]
      }
      """.trimIndent(),
    )
  }
}
