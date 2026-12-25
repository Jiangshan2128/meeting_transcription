package com.example.meetingrecording.audio

/**
 * 识别用 PCM 包装：读取时减去直流、乘语音段增益，并夹紧到 [-1, 1]。
 * 越界补零保持为 0，不改写底层原始采样。
 */
class GainPcmWindowSource(
  private val source: PcmWindowSource,
  val result: SpeechGainResult,
) : PcmWindowSource {
  override val sampleCount: Long get() = source.sampleCount

  override fun read(startSample: Long, dst: FloatArray) {
    source.read(startSample, dst)
    if (dst.isEmpty()) return
    val available =
      if (startSample >= sampleCount) 0 else minOf(sampleCount - startSample, dst.size.toLong()).toInt()
    if (available <= 0) return
    val gain = result.gain
    val dcOffset = result.dcOffset
    if (gain == 1f && dcOffset == 0f) return
    for (i in 0 until available) {
      dst[i] = ((dst[i] - dcOffset) * gain).coerceIn(-1f, 1f)
    }
  }
}
