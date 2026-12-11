package com.example.meetingrecording.domain.port

/**
 * 声纹提取引擎端口：16 kHz mono float PCM → 固定维度说话人 embedding。
 * 与具体模型解耦；sherpa CAM++ 或未来其它声纹模型都实现本接口，便于替换。
 */
interface VoiceprintEngine : AutoCloseable {
  /** 提取声纹向量（返回数组长度即 embedding 维度）。 */
  suspend fun extract(samples: FloatArray, sampleRate: Int = 16_000): FloatArray
}
