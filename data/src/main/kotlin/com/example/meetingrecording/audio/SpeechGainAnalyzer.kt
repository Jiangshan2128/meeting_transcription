package com.example.meetingrecording.audio

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 识别前语音段增益的分析结果。 */
data class SpeechGainResult(
  val gain: Float,
  val dcOffset: Float,
  val speechRms: Float,
  val peak: Float,
  val speechFrames: Int,
)

/**
 * 按 20 ms 帧扫描 PCM，估计语音段 RMS，并给出只放大、不衰减的整段增益。
 * 不把整段音频读进内存。
 */
object SpeechGainAnalyzer {
  const val TARGET_SPEECH_RMS = 0.1f
  const val MAX_GAIN = 10f
  const val FRAME_MS = 20
  const val MIN_SPEECH_RMS = 0.002f
  const val MIN_SPEECH_FRAMES = 10

  fun analyze(source: PcmWindowSource, sampleRate: Int = 16_000): SpeechGainResult {
    require(sampleRate > 0) { "sampleRate=$sampleRate" }
    val sampleCount = source.sampleCount
    if (sampleCount <= 0L) {
      return SpeechGainResult(gain = 1f, dcOffset = 0f, speechRms = 0f, peak = 0f, speechFrames = 0)
    }

    val scan = scanFrames(source, sampleRate)
    val frameRms = scan.frameRms
    val dcOffset = scan.dcOffset
    val peak = scan.peak
    if (frameRms.isEmpty()) {
      return SpeechGainResult(gain = 1f, dcOffset = dcOffset, speechRms = 0f, peak = peak, speechFrames = 0)
    }

    val speechThreshold = scan.speechThreshold
    var speechSumSq = 0.0
    var speechFrames = 0
    for (rms in frameRms) {
      if (rms >= speechThreshold) {
        speechSumSq += rms * rms.toDouble()
        speechFrames++
      }
    }
    val speechRms = if (speechFrames > 0) sqrt(speechSumSq / speechFrames).toFloat() else 0f
    val gain = computeGain(speechRms, speechFrames)
    return SpeechGainResult(
      gain = gain,
      dcOffset = dcOffset,
      speechRms = speechRms,
      peak = peak,
      speechFrames = speechFrames,
    )
  }

  /** 分析后包装读取源；识别路径用这一路音频，原始文件保持不变。 */
  fun wrap(source: PcmWindowSource, sampleRate: Int = 16_000): GainPcmWindowSource {
    return GainPcmWindowSource(source, analyze(source, sampleRate))
  }

  /** 扫描 20 ms 帧，供增益估计和去静音共用。 */
  internal fun scanFrames(source: PcmWindowSource, sampleRate: Int = 16_000): SpeechFrameScan {
    val sampleCount = source.sampleCount
    val dcOffset = if (sampleCount > 0L) measureDcOffset(source, sampleCount) else 0f
    val frameSize = max(1, sampleRate * FRAME_MS / 1000)
    val frameRms = ArrayList<Float>(((sampleCount + frameSize - 1) / frameSize).toInt().coerceAtLeast(0))
    var peak = 0f
    val buf = FloatArray(CHUNK_SAMPLES)
    var offset = 0L
    var frameSumSq = 0.0
    var frameCount = 0

    fun finishFrame() {
      if (frameCount <= 0) return
      frameRms += sqrt(frameSumSq / frameCount).toFloat()
      frameSumSq = 0.0
      frameCount = 0
    }

    while (offset < sampleCount) {
      val n = minOf(CHUNK_SAMPLES.toLong(), sampleCount - offset).toInt()
      source.read(offset, buf)
      for (i in 0 until n) {
        val centered = buf[i] - dcOffset
        val abs = if (centered >= 0f) centered else -centered
        if (abs > peak) peak = abs
        frameSumSq += centered * centered.toDouble()
        frameCount++
        if (frameCount >= frameSize) finishFrame()
      }
      offset += n
    }
    finishFrame()

    val threshold = if (frameRms.isEmpty()) {
      Float.POSITIVE_INFINITY
    } else {
      val sorted = frameRms.toFloatArray()
      sorted.sort()
      val p20 = percentile(sorted, 0.20f)
      if (p20 < MIN_SPEECH_RMS) max(p20 * 3f, MIN_SPEECH_RMS) else MIN_SPEECH_RMS
    }
    return SpeechFrameScan(
      dcOffset = dcOffset,
      peak = peak,
      frameSize = frameSize,
      frameRms = frameRms,
      speechThreshold = threshold,
    )
  }

  internal fun computeGain(speechRms: Float, speechFrames: Int): Float {
    if (speechFrames < MIN_SPEECH_FRAMES) return 1f
    if (speechRms < MIN_SPEECH_RMS) return 1f
    if (speechRms >= TARGET_SPEECH_RMS) return 1f
    return min(MAX_GAIN, TARGET_SPEECH_RMS / speechRms)
  }

  private fun measureDcOffset(source: PcmWindowSource, sampleCount: Long): Float {
    val buf = FloatArray(CHUNK_SAMPLES)
    var offset = 0L
    var sum = 0.0
    while (offset < sampleCount) {
      val n = minOf(CHUNK_SAMPLES.toLong(), sampleCount - offset).toInt()
      source.read(offset, buf)
      for (i in 0 until n) sum += buf[i]
      offset += n
    }
    return (sum / sampleCount.toDouble()).toFloat()
  }

  private fun percentile(sorted: FloatArray, p: Float): Float {
    if (sorted.isEmpty()) return 0f
    val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
    return sorted[idx]
  }

  private const val CHUNK_SAMPLES = 4096
}

/** 20 ms 帧扫描结果。 */
internal data class SpeechFrameScan(
  val dcOffset: Float,
  val peak: Float,
  val frameSize: Int,
  val frameRms: List<Float>,
  val speechThreshold: Float,
)
