package com.example.meetingrecording.audio

import java.io.File
import kotlin.math.max
import kotlin.math.min

/** 预处理结果：输出文件已经去掉长静音并完成增益，后续识别把它当作原音频。 */
data class MeetingAudioPrepResult(
  val output: File,
  val inputSamples: Long,
  val outputSamples: Long,
  val keptRanges: Int,
  val gain: SpeechGainResult,
)

/**
 * 录音结束后的识别前预处理：
 * 1. 删除较长静音，句间短暂停顿保留
 * 2. 再按语音段 RMS 计算并写入增益
 * 不改写输入文件。
 */
object MeetingAudioPreprocessor {
  const val PAD_MS = 200
  const val KEEP_GAP_MS = 400

  fun prepare(
    input: File,
    output: File,
    sampleRate: Int = 16_000,
  ): MeetingAudioPrepResult {
    require(input.isFile) { "WAV 不存在: ${input.absolutePath}" }
    output.parentFile?.mkdirs()
    val trimmed = File(output.parentFile, output.nameWithoutExtension + ".trim.wav")
    try {
      val inputSamples: Long
      val keptRanges: Int
      WavPcmWindowSource(input).use { source ->
        inputSamples = source.sampleCount
        val ranges = speechKeepRanges(source, sampleRate)
        keptRanges = ranges.size
        writeRanges(source, ranges, trimmed, sampleRate) { sample -> sample }
      }

      val gain = WavPcmWindowSource(trimmed).use { trimmedSource ->
        val analyzed = SpeechGainAnalyzer.analyze(trimmedSource, sampleRate)
        WavPcmIo.write(output, trimmedSource.sampleCount, sampleRate) { start, dst ->
          trimmedSource.read(start, dst)
          val available = minOf(dst.size.toLong(), (trimmedSource.sampleCount - start).coerceAtLeast(0L)).toInt()
          for (i in 0 until available) {
            dst[i] = ((dst[i] - analyzed.dcOffset) * analyzed.gain).coerceIn(-1f, 1f)
          }
        }
        analyzed
      }

      val outputSamples = WavPcmWindowSource(output).use { it.sampleCount }
      return MeetingAudioPrepResult(
        output = output,
        inputSamples = inputSamples,
        outputSamples = outputSamples,
        keptRanges = keptRanges,
        gain = gain,
      )
    } finally {
      trimmed.delete()
    }
  }

  internal fun speechKeepRanges(
    source: PcmWindowSource,
    sampleRate: Int = 16_000,
    padMs: Int = PAD_MS,
    keepGapMs: Int = KEEP_GAP_MS,
  ): List<LongRange> {
    val sampleCount = source.sampleCount
    if (sampleCount <= 0L) return emptyList()
    val scan = SpeechGainAnalyzer.scanFrames(source, sampleRate)
    if (scan.frameRms.isEmpty()) return listOf(0L until sampleCount)

    val speech = BooleanArray(scan.frameRms.size)
    var speechFrames = 0
    for (i in scan.frameRms.indices) {
      if (scan.frameRms[i] >= scan.speechThreshold) {
        speech[i] = true
        speechFrames++
      }
    }
    if (speechFrames < SpeechGainAnalyzer.MIN_SPEECH_FRAMES) {
      return listOf(0L until sampleCount)
    }

    val padFrames = max(0, padMs / SpeechGainAnalyzer.FRAME_MS)
    val expanded = BooleanArray(speech.size)
    for (i in speech.indices) {
      if (!speech[i]) continue
      val from = max(0, i - padFrames)
      val to = min(speech.lastIndex, i + padFrames)
      for (j in from..to) expanded[j] = true
    }

    val raw = ArrayList<LongRange>()
    var i = 0
    while (i < expanded.size) {
      if (!expanded[i]) {
        i++
        continue
      }
      val startFrame = i
      while (i < expanded.size && expanded[i]) i++
      val start = startFrame.toLong() * scan.frameSize
      val end = min(sampleCount, i.toLong() * scan.frameSize)
      if (end > start) raw += start until end
    }
    if (raw.isEmpty()) return listOf(0L until sampleCount)

    val keepGap = sampleRate.toLong() * keepGapMs / 1000
    val merged = ArrayList<LongRange>()
    var current = raw.first()
    for (next in raw.drop(1)) {
      if (next.first - current.last - 1 <= keepGap) {
        current = current.first..max(current.last, next.last)
      } else {
        merged += current
        current = next
      }
    }
    merged += current
    return merged
  }

  private fun writeRanges(
    source: PcmWindowSource,
    ranges: List<LongRange>,
    output: File,
    sampleRate: Int,
    transform: (Float) -> Float,
  ) {
    val total = ranges.sumOf { it.last - it.first + 1 }
    WavPcmIo.write(output, total, sampleRate) { start, dst ->
      var written = 0
      var cursor = 0L
      val tmp = FloatArray(dst.size)
      for (range in ranges) {
        val rangeLen = range.last - range.first + 1
        val rangeOutStart = cursor
        val rangeOutEnd = cursor + rangeLen
        cursor = rangeOutEnd
        if (rangeOutEnd <= start) continue
        if (rangeOutStart >= start + dst.size) break
        val outFrom = max(start, rangeOutStart)
        val outTo = min(start + dst.size, rangeOutEnd)
        val n = (outTo - outFrom).toInt()
        val srcStart = range.first + (outFrom - rangeOutStart)
        source.read(srcStart, tmp)
        for (i in 0 until n) {
          dst[written + i] = transform(tmp[i])
        }
        written += n
        if (written >= dst.size) break
      }
      if (written < dst.size) dst.fill(0f, written, dst.size)
    }
  }
}
