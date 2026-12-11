package com.example.meetingrecording.domain.model

/** 一段 PCM（16 kHz mono float），[tAbsSec] 为会话相对音频时间起点。 */
data class PcmChunk(
  val samples: FloatArray,
  val sampleRate: Int = 16_000,
  val tAbsSec: Double,
) {
  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is PcmChunk) return false
    return sampleRate == other.sampleRate &&
      tAbsSec == other.tAbsSec &&
      samples.contentEquals(other.samples)
  }

  override fun hashCode(): Int {
    var result = samples.contentHashCode()
    result = 31 * result + sampleRate
    result = 31 * result + tAbsSec.hashCode()
    return result
  }
}

data class AsrDelta(
  val text: String,
  val startSec: Double,
  val endSec: Double,
  val isFinal: Boolean,
  /** 可选：各 token 起点（秒，音频时间）；无则 Fusion 用推断铺开。 */
  val tokenStartsSec: List<Double>? = null,
)

data class SpeakerTurn(
  val speakerId: Int,
  val startSec: Double,
  val endSec: Double,
  val confidence: Float = 1f,
)
