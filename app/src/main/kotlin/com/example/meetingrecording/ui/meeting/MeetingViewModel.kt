package com.example.meetingrecording.ui.meeting

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.meetingrecording.asr.AsrModelCatalog
import com.example.meetingrecording.asr.AsrModelOption
import com.example.meetingrecording.data.model.LocalModelProvider
import com.example.meetingrecording.data.model.ModelManifest
import com.example.meetingrecording.data.model.HttpModelDownloader
import com.example.meetingrecording.data.offline.MeetingOutputConfig
import com.example.meetingrecording.eval.DownloadMeetingEvalSync
import com.example.meetingrecording.voiceprint.LocalVoiceprintStore
import com.example.meetingrecording.voiceprint.VoiceprintEngineFactory
import com.example.meetingrecording.voiceprint.VoiceprintRecorder
import com.example.meetingrecording.domain.event.TranscriptEvent
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.port.ModelBundlePaths
import com.example.meetingrecording.domain.port.ModelReadyState
import com.example.meetingrecording.eval.EvalExport
import com.example.meetingrecording.eval.EvalOpenTarget
import com.example.meetingrecording.service.MeetingForegroundService
import com.example.meetingrecording.service.MeetingPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** 配置文件中声明的一种 ASR 模型在设备上的状态。 */
data class AsrModelUi(
  val id: String,
  val name: String,
  val description: String,
  val available: Boolean,
  val modelDir: String,
  val missingFiles: List<String>,
)

data class AsrModelsUiState(
  val models: List<AsrModelUi> = emptyList(),
  val selectedId: String = "",
)

/** 识别结束后，电脑上打开 ASR / Diar 评测结果的界面状态。 */
data class EvalUiState(
  val latestRunId: String? = null,
  val runCount: Int = 0,
  val hasHistory: Boolean = false,
  val uploading: Boolean = false,
  val status: String = "",
)

class MeetingViewModel(app: Application) : AndroidViewModel(app) {
  /** 正式路径：缺模型则联网下载；失败则 Failed（不再默认可开假引擎）。 */
  private val models = LocalModelProvider(app, allowMissingForDev = false)
  private val voiceprintStore = LocalVoiceprintStore(app)
  private var bundle: ModelBundlePaths? = null
  private val prefs = app.getSharedPreferences("meeting", Context.MODE_PRIVATE)
  private val modelsRoot: File get() = File(getApplication<Application>().filesDir, "models")
  private val asrCatalog: List<AsrModelOption> =
    runCatching { AsrModelCatalog.load(app) }.getOrElse { emptyList() }
  private val _asrModels = MutableStateFlow<List<AsrModelUi>>(emptyList())
  private val _selectedAsrModelId = MutableStateFlow(
    prefs.getString(KEY_ASR_MODEL, "").orEmpty(),
  )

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
  private val _evalRunId = MutableStateFlow<String?>(null)
  private val _evalRunCount = MutableStateFlow(0)
  private val _evalHasHistory = MutableStateFlow(false)
  private val _evalUploading = MutableStateFlow(false)
  private val _evalStatus = MutableStateFlow("")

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

  val asrModelsState: StateFlow<AsrModelsUiState> = combine(
    _asrModels, _selectedAsrModelId,
  ) { models, selectedId -> AsrModelsUiState(models, selectedId) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AsrModelsUiState())

  val evalState: StateFlow<EvalUiState> = combine(
    _evalRunId, _evalRunCount, _evalHasHistory, _evalUploading, _evalStatus,
  ) { runId, runCount, hasHistory, uploading, status ->
    EvalUiState(runId, runCount, hasHistory, uploading, status)
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EvalUiState())

  init {
    refreshAsrModels()
    viewModelScope.launch(Dispatchers.IO) {
      syncDownloadEvalResults()
      refreshEvalHistory()
    }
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
            refreshEvalHistory(event.evalRunId)
            _status.value = when {
              event.utterances.isEmpty() && event.transcriptPath == null && event.audioExportPath != null ->
                "录音已保存"
              event.utterances.isEmpty() && event.transcriptPath == null -> "处理完成（无结果）"
              else -> "处理完成" + (event.transcriptPath?.let { " · 已保存" } ?: "")
            }
            if (event.evalRunId != null) {
              _evalStatus.value = "识别结束，可把本机全部 ${_evalRunCount.value} 轮结果投射到电脑对比"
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

  /** 根据配置文件重新计算每个模型是否已安装，并保证选中的模型可用。 */
  private fun refreshAsrModels() {
    val root = modelsRoot
    val models = asrCatalog.map { option ->
      val missing = option.missingFiles(root)
      AsrModelUi(
        id = option.id,
        name = option.name,
        description = option.description,
        available = missing.isEmpty(),
        modelDir = option.modelDir,
        missingFiles = missing,
      )
    }
    _asrModels.value = models
    val current = _selectedAsrModelId.value
    val chosen = models.firstOrNull { it.id == current && it.available }?.id
      ?: models.firstOrNull { it.available }?.id
      ?: models.firstOrNull()?.id.orEmpty()
    if (chosen != current) {
      _selectedAsrModelId.value = chosen
      if (chosen.isNotEmpty()) prefs.edit().putString(KEY_ASR_MODEL, chosen).apply()
    }
  }

  fun selectAsrModel(id: String) {
    if (MeetingForegroundService.phase.value != MeetingPhase.Idle) return
    val option = _asrModels.value.firstOrNull { it.id == id } ?: return
    if (!option.available) return
    _selectedAsrModelId.value = id
    prefs.edit().putString(KEY_ASR_MODEL, id).apply()
    refreshEngineHint()
  }

  private fun refreshEngineHint() {
    refreshAsrModels()
    val root = modelsRoot
    fun ready(rel: String, expected: Long): Boolean {
      val f = File(root, rel)
      return f.isFile && HttpModelDownloader.sizeOk(f.length(), expected)
    }
    val selected = _asrModels.value.firstOrNull { it.id == _selectedAsrModelId.value }
    val asrOk = selected?.available == true
    val vadOk = ModelManifest.files
      .first { it.id == "silero-vad" }
      .let { ready(it.relativePath, it.expectedBytes) }
    val diarOk = ModelManifest.files
      .filter { it.id.startsWith("nemo-") }
      .all { ready(it.relativePath, it.expectedBytes) }
    _usingFake.value = !asrOk || !vadOk || !diarOk
    _engineHint.value = buildString {
      append(
        if (selected != null && selected.available && vadOk) {
          "${selected.name} + Silero VAD"
        } else {
          "ASR/VAD 未就绪"
        },
      )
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
    _evalStatus.value = ""
    _status.value = "正在开始录音…"
    MeetingForegroundService.start(getApplication())
  }

  fun stopMeeting() {
    _status.value = "正在结束并处理…"
    MeetingForegroundService.stop(
      context = getApplication(),
      runAsr = _runAsr.value,
      runDiar = _runDiar.value,
      runVoiceprint = _runVoiceprint.value,
      asrModelId = _selectedAsrModelId.value,
    )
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
    _evalStatus.value = ""
    _status.value = "准备处理测试文件…"
    MeetingForegroundService.processAudioFile(
      context = getApplication(),
      audioUri = uri.toString(),
      runAsr = _runAsr.value,
      runDiar = _runDiar.value,
      runVoiceprint = _runVoiceprint.value,
      asrModelId = _selectedAsrModelId.value,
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

  /** 上传设备上的全部评测结果，并让电脑打开对比页。 */
  fun openEvalOnPc(target: EvalOpenTarget) {
    if (MeetingForegroundService.phase.value != MeetingPhase.Idle) return
    if (_evalUploading.value) return
    val root = getApplication<Application>().filesDir
    if (!EvalExport.hasHistory(root)) {
      _evalStatus.value = "还没有可打开的评测结果"
      return
    }
    viewModelScope.launch {
      _evalUploading.value = true
      val count = EvalExport.runCount(root)
      _evalStatus.value = "正在上传本机全部结果到电脑…"
      try {
        withContext(Dispatchers.IO) {
          syncDownloadEvalResults()
          EvalExport.uploadAll(root, target)
        }
        val uploaded = EvalExport.runCount(root)
        _evalStatus.value = when (target) {
          EvalOpenTarget.Index -> "已上传全部 $uploaded 轮，请在电脑上对比每一次结果"
          EvalOpenTarget.Asr -> "已上传全部 $uploaded 轮，电脑正在打开 ASR 对比页"
          EvalOpenTarget.Diar -> "已上传全部 $uploaded 轮，电脑正在打开 Diar 对比页"
          EvalOpenTarget.Insight -> "已上传全部 $uploaded 轮，电脑正在打开结构化结果对比页"
        }
        refreshEvalHistory()
      } catch (t: Throwable) {
        _evalStatus.value = "上传失败，请先在电脑运行接收脚本: ${t.message}"
      } finally {
        _evalUploading.value = false
      }
    }
  }

  private fun refreshEvalHistory(preferredRunId: String? = null) {
    val root = getApplication<Application>().filesDir
    val count = EvalExport.runCount(root)
    _evalRunCount.value = count
    _evalHasHistory.value = count > 0
    _evalRunId.value = preferredRunId ?: EvalExport.latestRunId(root)
  }

  /** 把 Download/meeting 里的历史 asr/diar 文本和结构化摘要导入评测目录。 */
  private fun syncDownloadEvalResults() {
    val app = getApplication<Application>()
    runCatching {
      DownloadMeetingEvalSync.sync(
        context = app,
        rootDir = app.filesDir,
        outputDir = MeetingOutputConfig.load(app).asrOutputDir,
      )
    }
  }

  fun renameSpeaker(speakerId: Int, name: String) {
    val trimmed = name.trim().ifEmpty { "说话人${speakerId + 1}" }
    _utterances.value = _utterances.value.map { u ->
      if (u.speakerId == speakerId) u.copy(displayName = trimmed) else u
    }
  }

  private companion object {
    const val KEY_ASR_MODEL = "asr_model_id"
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
