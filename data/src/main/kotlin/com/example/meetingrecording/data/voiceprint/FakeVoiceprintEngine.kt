package com.example.meetingrecording.data.voiceprint

import com.example.meetingrecording.domain.port.VoiceprintEngine

/**
 * 无模型时的假声纹引擎：由输入能量派生确定性向量（192 维，对齐 CAM++），供无模型冒烟/UI 联调。
 */
class FakeVoiceprintEngine(private val dim: Int = 192) : VoiceprintEngine {
  override suspend fun extract(samples: FloatArray, sampleRate: Int): FloatArray {
    var energy = 0.0
    for (s in samples) energy += (s * s).toDouble()
    val seed = (energy * 1e4).toLong().coerceAtLeast(1L)
    return FloatArray(dim) { i ->
      val x = ((seed + i * 31L) * 48271L) % Int.MAX_VALUE
      (x.toDouble() / Int.MAX_VALUE * 2 - 1).toFloat()
    }
  }

  override fun close() = Unit
}
