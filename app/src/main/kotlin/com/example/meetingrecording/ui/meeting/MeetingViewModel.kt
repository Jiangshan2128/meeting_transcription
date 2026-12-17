package com.example.meetingrecording.ui.meeting

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.meetingrecording.data.model.LocalModelProvider
import com.example.meetingrecording.data.model.ModelManifest
import com.example.meetingrecording.data.model.HttpModelDownloader
import com.example.meetingrecording.data.voiceprint.LocalVoiceprintStore
import com.example.meetingrecording.data.voiceprint.VoiceprintEngineFactory
import com.example.meetingrecording.data.voiceprint.VoiceprintRecorder
import com.example.meetingrecording.domain.event.TranscriptEvent
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.port.ModelBundlePaths
import com.example.meetingrecording.domain.port.ModelReadyState
import com.example.meetingrecording.service.MeetingForegroundService
import com.example.meetingrecording.service.MeetingPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class MeetingUiState(
  val modelState: ModelReadyState = ModelReadyState.Checking,
  val modelError: String? = null,
  val modelProgress: Float = 0f,
  val modelProgressLabel: String = "",
  val phase: MeetingPhase = MeetingPhase.Idle,
  val progress: Float = 0f,
  val status: String = "",
  val engineHint: String = "",
  val usingFake: Boolean = true,
  val utterances: List<Utterance> = emptyList(),
  val transcriptPath: String? = null,
  val audioExportPath: String? = null,
  val runAsr: Boolean = true,
  val runDiar: Boolean = true,
  val runVoiceprint: Boolean = true,
)

/** 声纹功能独立 UI 状态（与会议转写状态解耦）。 */
data class VoiceprintUiState(
  val recording: Boolean = false,
  val status: String = "",
  val names: List<String> = emptyList(),
)

class MeetingViewModel(app: Application) : AndroidViewModel(app) {
  /** 正式路径：缺模型则联网下载；失败则 Failed（不再默认可开假引擎）。 */
  private val models = LocalModelProvider(app, allowMissingForDev = false)
  private val voiceprintStore = LocalVoiceprintStore(app)
  private var bundle: ModelBundlePaths? = null

  private val _status = MutableStateFlow("准备中")
  private val _progress = MutableStateFlow(0f)
  private val _engineHint = MutableStateFlow("")
  private val _usingFake = MutableStateFlow(true)
  private val _utterances = MutableStateFlow<List<Utterance>>(emptyList())
  private val _path = MutableStateFlow<String?>(null)
  private val _audioExport = MutableStateFlow<String?>(null)
  private val _runAsr = MutableStateFlow(true)
  private val _runDiar = MutableStateFlow(true)
  private val _runVoiceprint = MutableStateFlow(true)
  private val _voiceprintRecording = MutableStateFlow(false)
  private val _voiceprintStatus = MutableStateFlow("")
  private val _voiceprintNames = MutableStateFlow<List<String>>(emptyList())

  private data class LocalBits(
    val status: String,
    val progress: Float,
    val engineHint: String,
    val usingFake: Boolean,
    val utterances: List<Utterance>,
    val path: String?,
    val audioExportPath: String?,
    val runAsr: Boolean,
    val runDiar: Boolean,
    val runVoiceprint: Boolean,
  )

  private val localBits: StateFlow<LocalBits> = combine(
    combine(_status, _progress, _engineHint, _usingFake) { status, progress, hint, fake ->
      Quad(status, progress, hint, fake)
    },
    _utterances,
    _path,
    combine(_audioExport, _runAsr, _runDiar, _runVoiceprint) { audio, asr, diar, voiceprint ->
      Quad(audio, asr, diar, voiceprint)
    },
  ) { q, utts, path, flags ->
    LocalBits(q.a, q.b, q.c, q.d, utts, path, flags.a, flags.b, flags.c, flags.d)
  }.stateIn(
    viewModelScope,
    SharingStarted.Eagerly,
    LocalBits("准备中", 0f, "", true, emptyList(), null, null, true, true, true),
  )

  private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

  val uiState: StateFlow<MeetingUiState> = combine(
    models.state,
    models.lastError,
    models.downloadProgress,
    MeetingForegroundService.phase,
    localBits,
  ) { modelState, modelError, modelProg, phase, local ->
    MeetingUiState(
      modelState = modelState,
      modelError = modelError,
      modelProgress = modelProg.first,
      modelProgressLabel = modelProg.second,
      phase = phase,
      progress = local.progress,
      status = local.status,
      engineHint = local.engineHint,
      usingFake = local.usingFake,
      utterances = local.utterances,
      transcriptPath = local.path,
      audioExportPath = local.audioExportPath,
      runAsr = local.runAsr,
      runDiar = local.runDiar,
      runVoiceprint = local.runVoiceprint,
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MeetingUiState())

  val voiceprintState: StateFlow<VoiceprintUiState> = combine(
    _voiceprintRecording, _voiceprintStatus, _voiceprintNames,
  ) { recording, status, names -> VoiceprintUiState(recording, status, names) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VoiceprintUiState())

  init {
    viewModelScope.launch {
      runCatching { models.ensureReady() }
        .onSuccess { b ->
          bundle = b
          refreshEngineHint()
          _status.value = "离线模式就绪 · ${_engineHint.value}"
        }
        .onFailure {
          _status.value = it.message ?: "模型准备失败"
        }
    }
    viewModelScope.launch {
      _voiceprintNames.value = voiceprintStore.listNames()
    }
    viewModelScope.launch {
      MeetingForegroundService.lastEvent.collect { event ->
        when (event) {
          is TranscriptEvent.Status -> _status.value = event.message
          is TranscriptEvent.ModelProgress -> {
            _progress.value = event.fraction
            _status.value = event.label
          }
          TranscriptEvent.Ready -> {
            refreshEngineHint()
            _status.value = "录音中 · ${_engineHint.value}"
          }
          is TranscriptEvent.UtteranceSnapshot -> {
            _utterances.value = event.utterances
          }
          is TranscriptEvent.Complete -> {
            _utterances.value = event.utterances
            _path.value = event.transcriptPath
            _audioExport.value = event.audioExportPath
            _progress.value = 1f
            _status.value = when {
              event.utterances.isEmpty() && event.transcriptPath == null && event.audioExportPath != null ->
                "录音已保存"
              event.utterances.isEmpty() && event.transcriptPath == null -> "处理完成（无结果）"
              else -> "处理完成" + (event.transcriptPath?.let { " · 已保存" } ?: "")
            }
          }
          is TranscriptEvent.Failed -> {
            _status.value = "错误: ${event.error}"
            _progress.value = 0f
          }
          else -> Unit
        }
      }
    }
  }

  private fun refreshEngineHint() {
    val root = File(getApplication<Application>().filesDir, "models")
    fun ready(rel: String, expected: Long): Boolean {
      val f = File(root, rel)
      return f.isFile && HttpModelDownloader.sizeOk(f.length(), expected)
    }
    val offlineOk = ModelManifest.archives.flatMap { it.members }.all {
      ready(it.relativePath, it.expectedBytes)
    }
    val vadOk = ModelManifest.files
      .first { it.id == "silero-vad" }
      .let { ready(it.relativePath, it.expectedBytes) }
    val diarOk = ModelManifest.files
      .filter { it.id.startsWith("nemo-") }
      .all { ready(it.relativePath, it.expectedBytes) }
    _usingFake.value = !offlineOk || !vadOk || !diarOk
    _engineHint.value = buildString {
      append(if (offlineOk && vadOk) "Offline X-ASR + Silero VAD" else "ASR/VAD 未就绪")
      append(" · ")
      append(if (diarOk) "Nemotron offline" else "Diar 未就绪")
    }
  }

  fun retryPrepareModels() {
    viewModelScope.launch {
      _status.value = "重新准备模型…"
      runCatching { models.ensureReady() }
        .onSuccess { b ->
          bundle = b
          refreshEngineHint()
          _status.value = "离线模式就绪 · ${_engineHint.value}"
        }
        .onFailure { _status.value = it.message ?: "模型准备失败" }
    }
  }

  fun startMeeting() {
    _path.value = null
    _audioExport.value = null
    _utterances.value = emptyList()
    _progress.value = 0f
    _status.value = "正在开始录音…"
    MeetingForegroundService.start(getApplication())
  }

  fun stopMeeting() {
    _status.value = "正在结束并处理…"
    MeetingForegroundService.stop(getApplication(), _runAsr.value, _runDiar.value, _runVoiceprint.value)
  }

  /** 选择本地音频文件进行离线测试，与录音走同一条 ASR/Diar/Voiceprint/Fusion 流水线。 */
  fun processAudioFile(uri: Uri) {
    if (MeetingForegroundService.phase.value != MeetingPhase.Idle) return
    if (!_runAsr.value && !_runDiar.value) {
      _status.value = "请至少开启 ASR 或 Diar"
      return
    }
    _path.value = null
    _audioExport.value = null
    _utterances.value = emptyList()
    _progress.value = 0f
    _status.value = "准备处理测试文件…"
    MeetingForegroundService.processAudioFile(
      context = getApplication(),
      audioUri = uri.toString(),
      runAsr = _runAsr.value,
      runDiar = _runDiar.value,
      runVoiceprint = _runVoiceprint.value,
    )
  }

  fun setRunAsr(enabled: Boolean) {
    if (MeetingForegroundService.phase.value == MeetingPhase.Processing) return
    _runAsr.value = enabled
  }

  fun setRunDiar(enabled: Boolean) {
    if (MeetingForegroundService.phase.value == MeetingPhase.Processing) return
    _runDiar.value = enabled
  }

  fun setRunVoiceprint(enabled: Boolean) {
    if (MeetingForegroundService.phase.value == MeetingPhase.Processing) return
    if (!_runDiar.value) return
    _runVoiceprint.value = enabled
  }

  fun renameSpeaker(speakerId: Int, name: String) {
    val trimmed = name.trim().ifEmpty { "说话人${speakerId + 1}" }
    _utterances.value = _utterances.value.map { u ->
      if (u.speakerId == speakerId) u.copy(displayName = trimmed) else u
    }
  }

  fun recordVoiceprint(name: String) {
    if (_voiceprintRecording.value) return
    viewModelScope.launch {
      _voiceprintRecording.value = true
      _voiceprintStatus.value = "正在录制声纹（4 秒），请朗读屏幕上的文本…"
      try {
        val b = bundle ?: error("模型尚未就绪")
        val pcm = VoiceprintRecorder().record(4f)
        _voiceprintStatus.value = "正在提取声纹…"
        val engine = VoiceprintEngineFactory.create(b)
        val embedding = try {
          engine.extract(pcm)
        } finally {
          runCatching { engine.close() }
        }
        voiceprintStore.save(name, embedding)
        _voiceprintNames.value = voiceprintStore.listNames()
        _voiceprintStatus.value = "已保存「$name」（${embedding.size} 维）"
      } catch (t: Throwable) {
        _voiceprintStatus.value = "声纹录制失败: ${t.message}"
      } finally {
        _voiceprintRecording.value = false
      }
    }
  }
}
