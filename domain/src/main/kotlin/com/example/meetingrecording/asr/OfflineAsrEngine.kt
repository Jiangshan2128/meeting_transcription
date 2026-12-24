package com.example.meetingrecording.asr

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.AsrDelta

/**
 * 离线 ASR 能力接口：对一段只读 PCM 窗口源做批处理转写。
 * 实现按窗口读取音频，不得要求整段 PCM 驻留内存；模型路径等实现细节留在具体适配器/工厂。
 */
interface OfflineAsrEngine : AutoCloseable {
  suspend fun transcribe(
    pcm: PcmWindowSource,
    sampleRate: Int = 16_000,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<AsrDelta>
}
