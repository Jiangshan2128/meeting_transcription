package com.example.meetingrecording.data.fake

import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.AsrEngine
import com.example.meetingrecording.domain.port.DiarizationEngine
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * 无真实模型时的冒烟引擎：根据能量输出假转写与假说话人，验证 Session/Fusion/UI。
 */
class FakeAsrEngine : AsrEngine {
  private val _deltas = MutableSharedFlow<AsrDelta>(
    extraBufferCapacity = 32,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )
  private var fedSec = 0.0
  private var lastEmit = 0.0
  private var phraseIndex = 0

  override suspend fun warmUp() = Unit

  override fun push(chunk: PcmChunk) {
    val dur = chunk.samples.size / chunk.sampleRate.toDouble()
    val start = fedSec
    fedSec += dur
    // 仅偶尔提醒一次，避免被误当成真实转写
    if (fedSec - lastEmit < 8.0) return
    lastEmit = fedSec
    phraseIndex++
    val text = when (phraseIndex) {
      1 -> "【假 ASR】未找到 files/models/xasr，当前没有真实转写。"
      2 -> "【假 ASR】请运行 scripts/fetch_xasr_models.ps1 后 adb push 到设备。"
      else -> "【假 ASR】仍在录音流水线冒烟（第 ${phraseIndex} 次提示），非模型输出。"
    }
    _deltas.tryEmit(
      AsrDelta(
        text = text,
        startSec = start,
        endSec = fedSec,
        isFinal = true,
      ),
    )
  }

  override fun deltas(): Flow<AsrDelta> = _deltas.asSharedFlow()

  override suspend fun finish() = Unit

  override fun close() = Unit
}

class FakeDiarizationEngine : DiarizationEngine {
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
