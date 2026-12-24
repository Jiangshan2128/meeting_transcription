package com.example.meetingrecording.diar

import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.model.SpeakerTurn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 无真实模型时的流式 Diar 冒烟引擎：按时间片交替输出两个说话人。
 */
class FakeDiarizationEngine : StreamingDiarizationEngine {
  private val _turns = MutableSharedFlow<List<SpeakerTurn>>(
    extraBufferCapacity = 8,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )
  private var fedSec = 0.0
  private val turns = ArrayList<SpeakerTurn>()

  override suspend fun warmUp() = Unit

  override fun push(chunk: PcmChunk) {
    val dur = chunk.samples.size / chunk.sampleRate.toDouble()
    val start = fedSec
    fedSec += dur
    val speaker = ((fedSec / 3.0).toInt()) % 2
    val last = turns.lastOrNull()
    if (last != null && last.speakerId == speaker) {
      turns[turns.lastIndex] = last.copy(endSec = fedSec)
    } else {
      turns += SpeakerTurn(speakerId = speaker, startSec = start, endSec = fedSec)
    }
    _turns.tryEmit(turns.toList())
  }

  override fun turns(): Flow<List<SpeakerTurn>> = _turns.asSharedFlow()

  override suspend fun finish() = Unit

  override fun close() = Unit
}
