package com.example.meetingrecording.domain.port

import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.model.SpeakerTurn
import kotlinx.coroutines.flow.Flow

interface AudioSource {
  /** 推送 16 kHz mono PCM；取消收集即停止录音。 */
  fun stream(): Flow<PcmChunk>
}

interface AsrEngine : AutoCloseable {
  suspend fun warmUp()
  fun push(chunk: PcmChunk)
  fun deltas(): Flow<AsrDelta>
  suspend fun finish()
}

interface DiarizationEngine : AutoCloseable {
  suspend fun warmUp()
  fun push(chunk: PcmChunk)
  fun turns(): Flow<List<SpeakerTurn>>
  suspend fun finish()
}

interface TranscriptStore {
  suspend fun save(meetingId: String, plainText: String): String
}
