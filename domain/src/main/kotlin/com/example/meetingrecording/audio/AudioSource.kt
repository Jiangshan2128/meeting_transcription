package com.example.meetingrecording.audio

import com.example.meetingrecording.domain.model.PcmChunk
import kotlinx.coroutines.flow.Flow

/** 流式音频输入能力接口：推送 16 kHz mono PCM；取消收集即停止录音。 */
interface AudioSource {
  fun stream(): Flow<PcmChunk>
}
