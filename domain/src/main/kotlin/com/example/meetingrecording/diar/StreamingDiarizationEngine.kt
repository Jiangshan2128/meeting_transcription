package com.example.meetingrecording.diar

import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.model.SpeakerTurn
import kotlinx.coroutines.flow.Flow

/**
 * 流式说话人分离能力接口：边喂 PCM 边更新说话人轮次。
 * 与离线 [OfflineDiarizationEngine] 分开定义。
 */
interface StreamingDiarizationEngine : AutoCloseable {
  suspend fun warmUp()
  fun push(chunk: PcmChunk)
  fun turns(): Flow<List<SpeakerTurn>>
  suspend fun finish()
}
