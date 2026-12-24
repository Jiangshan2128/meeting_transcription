package com.example.meetingrecording.domain.session

import com.example.meetingrecording.domain.event.TranscriptEvent
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.fusion.SpeakerAttribution
import com.example.meetingrecording.domain.fusion.SpeakerRoster
import com.example.meetingrecording.asr.StreamingAsrEngine
import com.example.meetingrecording.audio.AudioSource
import com.example.meetingrecording.diar.StreamingDiarizationEngine
import com.example.meetingrecording.domain.port.TranscriptStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * 编排：PCM 扇出 → ASR∥Diar → Fusion → UtteranceSnapshot。
 */
class MeetingSession(
  private val scope: CoroutineScope,
  private val audioSource: AudioSource,
  private val asr: StreamingAsrEngine,
  private val diar: StreamingDiarizationEngine?,
  private val store: TranscriptStore,
  private val roster: SpeakerRoster = SpeakerRoster(),
  private val attribution: SpeakerAttribution = SpeakerAttribution(roster),
  private val snapshotEveryMs: Long = 500L,
) {
  private val _events = MutableSharedFlow<TranscriptEvent>(
    replay = 1,
    extraBufferCapacity = 64,
    onBufferOverflow = BufferOverflow.DROP_OLDEST,
  )
  val events: SharedFlow<TranscriptEvent> = _events.asSharedFlow()

  private val mutex = Mutex()
  private var jobs: List<Job> = emptyList()
  private var meetingId: String = ""
  private var lastUtterances: List<Utterance> = emptyList()

  val speakerRoster: SpeakerRoster get() = roster

  suspend fun start() {
    // 仅取消旧流水线，不要 emit Complete：否则 Service 会把 running 打回 false，结束按钮一直灰掉
    resetJobs()
    meetingId = UUID.randomUUID().toString()
    lastUtterances = emptyList()
    _events.emit(TranscriptEvent.Status("预热中…"))
    asr.warmUp()
    diar?.warmUp()
    _events.emit(TranscriptEvent.Ready)

    val pcmFanout = MutableSharedFlow<com.example.meetingrecording.domain.model.PcmChunk>(
      extraBufferCapacity = 32,
      onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val audioJob = scope.launch {
      audioSource.stream()
        .catch { e -> _events.emit(TranscriptEvent.Failed(e.message ?: "录音失败")) }
        .collect { chunk ->
          attribution.onAudioSec(chunk.tAbsSec + chunk.samples.size / chunk.sampleRate.toDouble())
          pcmFanout.emit(chunk)
        }
    }

    val asrPushJob = scope.launch {
      pcmFanout.collect { asr.push(it) }
    }

    val diarPushJob = scope.launch {
      if (diar == null) return@launch
      pcmFanout.collect { diar.push(it) }
    }

    val asrCollectJob = scope.launch {
      asr.deltas().collect { delta ->
        mutex.withLock { attribution.onAsrDelta(delta) }
      }
    }

    val diarCollectJob = scope.launch {
      if (diar == null) return@launch
      diar.turns().collect { turns ->
        mutex.withLock { attribution.onTurns(turns) }
      }
    }

    val snapshotJob = scope.launch {
      while (isActive) {
        delay(snapshotEveryMs)
        val (utterances, stable) = mutex.withLock { attribution.snapshot() }
        lastUtterances = utterances
        _events.emit(TranscriptEvent.UtteranceSnapshot(utterances, stable))
      }
    }

    jobs = listOf(audioJob, asrPushJob, diarPushJob, asrCollectJob, diarCollectJob, snapshotJob)
  }

  fun renameSpeaker(speakerId: Int, name: String) {
    roster.rename(speakerId, name)
    scope.launch {
      val (utterances, stable) = mutex.withLock { attribution.snapshot() }
      lastUtterances = utterances
      _events.emit(TranscriptEvent.UtteranceSnapshot(utterances, stable))
    }
  }

  suspend fun stop(): TranscriptEvent.Complete {
    val complete = stopInternal(save = true)
    // close 可能阻塞推理线程，放到 stop 末尾；外层 Service 有超时兜底
    releaseEngines()
    return complete
  }

  /** 释放 ASR/Diar 本地资源（LiteRT / sherpa 线程与模型）。可重复调用。 */
  fun releaseEngines() {
    runCatching { asr.close() }
    runCatching { diar?.close() }
  }

  private fun resetJobs() {
    jobs.forEach { it.cancel() }
    jobs = emptyList()
  }

  private suspend fun stopInternal(save: Boolean): TranscriptEvent.Complete {
    resetJobs()
    // finish 可能卡在引擎队列上：带超时，超时仍用当前快照落盘
    kotlinx.coroutines.withTimeoutOrNull(2_000) {
      runCatching { asr.finish() }
    }
    kotlinx.coroutines.withTimeoutOrNull(2_000) {
      runCatching { diar?.finish() }
    }
    val (utterances, _) = mutex.withLock { attribution.snapshot() }
    lastUtterances = utterances
    val text = attribution.renderPlainText(utterances)
    val path = if (save && text.isNotBlank()) {
      store.save(meetingId.ifEmpty { UUID.randomUUID().toString() }, text)
    } else null
    val complete = TranscriptEvent.Complete(
      utterances = utterances,
      speakerCount = utterances.mapNotNull { it.speakerId }.toSet().size.takeIf { it > 0 },
      transcriptPath = path,
    )
    _events.emit(complete)
    return complete
  }
}
