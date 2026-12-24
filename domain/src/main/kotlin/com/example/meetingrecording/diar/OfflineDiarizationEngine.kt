package com.example.meetingrecording.diar

import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.domain.model.SpeakerTurn

/**
 * 离线说话人分离能力接口：对一段只读 PCM 窗口源做批处理分离。
 * 实现按窗口读取音频，模型路径、阈值等细节留在具体适配器/工厂。
 */
interface OfflineDiarizationEngine : AutoCloseable {
  suspend fun diarize(
    pcm: PcmWindowSource,
    sampleRate: Int = 16_000,
    onProgress: ((Float, String) -> Unit)? = null,
  ): List<SpeakerTurn>
}
