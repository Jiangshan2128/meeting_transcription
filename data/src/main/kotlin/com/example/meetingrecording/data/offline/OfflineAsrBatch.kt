package com.example.meetingrecording.data.offline

import android.util.Log
import com.example.meetingrecording.data.offline.asr.SherpaVadOfflineAsr
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.port.PcmWindowSource
import java.io.File

/**
 * 离线 ASR 批处理入口：VAD 切段 + OfflineRecognizer。
 * 不再复用流式 OnlineRecognizer（与 MeetingSession / SherpaXAsrEngine 解耦）。
 */
class OfflineAsrBatch(
  private val offlineDir: File,
  private val vadModelFile: File,
) {
  suspend fun transcribe(
    pcm: PcmWindowSource,
    sampleRate: Int = 16_000,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<AsrDelta> {
    if (!SherpaVadOfflineAsr.isAvailable(offlineDir, vadModelFile)) {
      Log.w(
        TAG,
        "离线 ASR 回退假结果（缺 offline/VAD） offline=${offlineDir.absolutePath} " +
          "vad=${vadModelFile.absolutePath}",
      )
      onProgress?.invoke(0.45f, "ASR 假结果（缺 xasr-offline / silero-vad）")
      return fakeDeltas(pcm.sampleCount, sampleRate)
    }
    Log.i(
      TAG,
      "离线 ASR 使用 VAD+OfflineRecognizer samples=${pcm.sampleCount} " +
        "offline=${offlineDir.absolutePath}",
    )
    // sherpa Offline/VAD 非协程安全；整段在调用线程同步执行（Service 已在 Default 调度）
    return SherpaVadOfflineAsr(
      offlineDir = offlineDir,
      vadModelFile = vadModelFile,
      sampleRate = sampleRate,
    ).transcribe(pcm, onProgress)
  }

  private fun fakeDeltas(sampleCount: Long, sampleRate: Int): List<AsrDelta> {
    val duration = sampleCount / sampleRate.toDouble()
    if (duration < 0.5) {
      return listOf(
        AsrDelta(
          text = "【假 ASR】录音过短或未找到 xasr-offline / silero-vad。",
          startSec = 0.0,
          endSec = duration.coerceAtLeast(0.1),
          isFinal = true,
        ),
      )
    }
    val phrases = listOf(
      "【假 ASR】请拉取 offline + silero-vad 模型后 adb push。",
      "【假 ASR】脚本：scripts/fetch_xasr_offline_models.ps1、fetch_silero_vad.ps1。",
      "【假 ASR】离线流水线冒烟（非模型输出）。",
    )
    val step = (duration / phrases.size).coerceAtLeast(1.0)
    return phrases.mapIndexed { index, text ->
      val start = index * step
      val end = minOf(duration, (index + 1) * step)
      AsrDelta(text = text, startSec = start, endSec = end, isFinal = true)
    }
  }

  companion object {
    private const val TAG = "AdaTest"
  }
}
