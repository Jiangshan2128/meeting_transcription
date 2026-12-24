package com.example.meetingrecording.asr

import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.PcmChunk
import kotlinx.coroutines.flow.Flow

/**
 * 流式 ASR 能力接口：边喂 PCM 边产出一致性增量。
 * 与离线 [OfflineAsrEngine] 分开定义，避免一种接口承担两种生命周期。
 */
interface StreamingAsrEngine : AutoCloseable {
  suspend fun warmUp()
  fun push(chunk: PcmChunk)
  fun deltas(): Flow<AsrDelta>
  suspend fun finish()
}
