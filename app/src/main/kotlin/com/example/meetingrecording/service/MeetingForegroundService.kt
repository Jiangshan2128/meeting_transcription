package com.example.meetingrecording.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.meetingrecording.MainActivity
import com.example.meetingrecording.R
import com.example.meetingrecording.asr.AsrEngineFactory
import com.example.meetingrecording.asr.AsrModelCatalog
import com.example.meetingrecording.asr.FakeOfflineAsrEngine
import com.example.meetingrecording.audio.MeetingAudioPreprocessor
import com.example.meetingrecording.audio.WavPcmRecorder
import com.example.meetingrecording.audio.WavPcmWindowSource
import com.example.meetingrecording.diar.DiarEngineFactory
import com.example.meetingrecording.data.model.LocalModelProvider
import com.example.meetingrecording.data.offline.AsrResultFileWriter
import com.example.meetingrecording.data.offline.MeetingOutputConfig
import com.example.meetingrecording.data.store.LocalTranscriptStore
import com.example.meetingrecording.eval.DownloadMeetingEvalSync
import com.example.meetingrecording.eval.EvalExport
import com.example.meetingrecording.eval.EvalRun
import com.example.meetingrecording.feature.insight.MeetingInsightAutoSummarizer
import com.example.meetingrecording.feature.insight.MeetingInsightTrigger
import com.example.meetingrecording.domain.event.TranscriptEvent
import com.example.meetingrecording.domain.port.ModelBundlePaths
import com.example.meetingrecording.offline.DefaultOfflineMeetingPipeline
import com.example.meetingrecording.voiceprint.LocalVoiceprintStore
import com.example.meetingrecording.voiceprint.VoiceprintAttribution
import com.example.meetingrecording.voiceprint.VoiceprintEngineFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** 会议生命周期阶段（离线：录音 → 处理 → 空闲）。 */
enum class MeetingPhase {
  Idle,
  Recording,
  Processing,
}

/**
 * 麦克风类型前台服务（当前默认：离线模式）。
 * 开始 = 仅录音落盘；结束 = 批处理 ASR+Diar+Fusion。
 * 流式 MeetingSession 保留在 domain，此处不耦合。
 */
class MeetingForegroundService : Service() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var startJob: Job? = null
  private var stopJob: Job? = null
  private val stopRequested = AtomicBoolean(false)
  private var recorder: WavPcmRecorder? = null
  private var audioFile: File? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_START -> startMeeting()
      ACTION_STOP -> stopMeeting(intent)
      ACTION_PROCESS_FILE -> processFile(intent)
      ACTION_RENAME -> Log.i(TAG, "rename ignored in offline FGS（由 UI 本地处理）")
      ACTION_DIAG_DIAR -> {
        val name = intent.getStringExtra(EXTRA_WAV_NAME).orEmpty()
        diagDiar(name)
      }
    }
    return START_NOT_STICKY
  }

  /** 仅对已落盘 WAV 重跑 Diar，打印 uniqueSpeakers（排查用）。 */
  private fun diagDiar(wavName: String) {
    if (wavName.isBlank()) {
      Log.e(TAG, "diag diar: missing EXTRA_WAV_NAME")
      stopSelf()
      return
    }
    ensureChannel()
    runCatching {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        buildNotification("Diar 诊断中…"),
        if (Build.VERSION.SDK_INT >= 34) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
          0
        },
      )
    }
    setPhase(MeetingPhase.Processing)
    scope.launch {
      runCatching {
        val wav = File(File(filesDir, "recordings"), wavName)
        check(wav.isFile) { "录音不存在: ${wav.absolutePath}" }
        val bundle = LocalModelProvider(this@MeetingForegroundService, allowMissingForDev = false)
          .ensureReady()
        val diar = DiarEngineFactory.createOffline(bundle)
        val turns = try {
          val prepared = prepareWorkingWav(wav)
          try {
            WavPcmWindowSource(prepared).use { source -> diar.diarize(source) }
          } finally {
            if (prepared != wav) prepared.delete()
          }
        } finally {
          runCatching { diar.close() }
        }
        val ids = turns.map { it.speakerId }.toSortedSet()
        Log.i(
          TAG,
          "diag diar done wav=$wavName turns=${turns.size} uniqueSpeakers=${ids.size} ids=$ids",
        )
      }.onFailure {
        Log.e(TAG, "diag diar failed", it)
      }
      setPhase(MeetingPhase.Idle)
      stopSelfSafely()
    }
  }

  private fun startMeeting() {
    if (_phase.value != MeetingPhase.Idle) {
      Log.i(TAG, "start ignored: phase=${_phase.value}")
      return
    }
    stopRequested.set(false)
    ensureChannel()
    setPhase(MeetingPhase.Recording)
    _lastEvent.value = TranscriptEvent.Status("正在录音…")
    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      buildNotification("会议录音中"),
      if (Build.VERSION.SDK_INT >= 34) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
      } else {
        0
      },
    )

    startJob = scope.launch {
      runCatching {
        if (stopRequested.get()) return@runCatching
        val rec = WavPcmRecorder(this@MeetingForegroundService)
        recorder = rec
        audioFile = rec.start(scope)
        _lastEvent.value = TranscriptEvent.Status("录音中（结束后再转写）")
        Log.i(TAG, "offline recording started ${audioFile?.absolutePath}")
      }.onFailure {
        // 结束会议会 cancel startJob；勿把 Processing 打回 Idle
        if (stopRequested.get() || _phase.value == MeetingPhase.Processing) return@onFailure
        _lastEvent.value = TranscriptEvent.Failed(it.message ?: "启动录音失败")
        recorder = null
        audioFile = null
        setPhase(MeetingPhase.Idle)
        stopSelfSafely()
      }
    }
  }

  private fun stopMeeting(intent: Intent?) {
    if (stopJob?.isActive == true) {
      Log.i(TAG, "stop already in progress")
      return
    }
    if (_phase.value == MeetingPhase.Idle) {
      Log.i(TAG, "stop ignored: already idle")
      stopSelfSafely()
      return
    }
    if (_phase.value == MeetingPhase.Processing) {
      Log.i(TAG, "stop ignored: already processing")
      return
    }
    val runAsr = intent?.getBooleanExtra(EXTRA_RUN_ASR, true) ?: true
    val runDiar = intent?.getBooleanExtra(EXTRA_RUN_DIAR, true) ?: true
    val runVoiceprint = intent?.getBooleanExtra(EXTRA_RUN_VOICEPRINT, true) ?: true
    val asrModelId = intent?.getStringExtra(EXTRA_ASR_MODEL_ID)
    Log.i(
      TAG,
      "stop requested → process offline asr=$runAsr diar=$runDiar voiceprint=$runVoiceprint " +
        "asrModel=${asrModelId.orEmpty()}",
    )
    ensureChannel()
    runCatching {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        buildNotification("正在转写…"),
        if (Build.VERSION.SDK_INT >= 34) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
          0
        },
      )
    }
    stopRequested.set(true)
    setPhase(MeetingPhase.Processing)
    _lastEvent.value = TranscriptEvent.Status("停止录音，准备转写…")
    startJob?.cancel()

    stopJob = scope.launch {
      runCatching {
        val rec = recorder
        recorder = null
        val wav = if (rec != null) {
          rec.stop()
        } else {
          audioFile ?: error("无录音文件")
        }
        _lastEvent.value = TranscriptEvent.Status("正在预处理音频…")
        val workingWav = prepareWorkingWav(wav)
        audioFile = workingWav
        val outputDir = MeetingOutputConfig.load(this@MeetingForegroundService).asrOutputDir
        val exporter = AsrResultFileWriter(this@MeetingForegroundService, outputDir)
        val exportedWav = runCatching { exporter.copyFile(workingWav, workingWav.name) }
          .onFailure { Log.e(TAG, "保存录音到下载目录失败", it) }
          .getOrNull()
        if (exportedWav != null) {
          Log.i(TAG, "录音已写入 $exportedWav")
        }
        if (!runAsr && !runDiar) {
          _lastEvent.value = TranscriptEvent.Complete(
            utterances = emptyList(),
            speakerCount = 0,
            audioExportPath = exportedWav,
          )
          Log.i(TAG, "ASR 与 Diar 均关闭，仅保存预处理录音")
          return@runCatching
        }
        Log.i(TAG, "wav ready path=${workingWav.absolutePath} bytes=${workingWav.length()}")
        processWav(
          wav = workingWav,
          runAsr = runAsr,
          runDiar = runDiar,
          runVoiceprint = runVoiceprint,
          audioExportPath = exportedWav,
          asrModelId = asrModelId,
        )
      }.onFailure {
        Log.e(TAG, "offline process failed", it)
        _lastEvent.value = TranscriptEvent.Failed(it.message ?: "转写失败")
      }
      recorder = null
      setPhase(MeetingPhase.Idle)
      stopSelfSafely()
    }
  }

  /** 选择本地音频文件：复制到 cache 后走与录音相同的离线流水线。 */
  private fun processFile(intent: Intent?) {
    if (_phase.value != MeetingPhase.Idle) {
      Log.i(TAG, "process file ignored: phase=${_phase.value}")
      return
    }
    val audioUri = intent?.getStringExtra(EXTRA_AUDIO_URI)
    val runAsr = intent?.getBooleanExtra(EXTRA_RUN_ASR, true) ?: true
    val runDiar = intent?.getBooleanExtra(EXTRA_RUN_DIAR, true) ?: true
    val runVoiceprint = intent?.getBooleanExtra(EXTRA_RUN_VOICEPRINT, true) ?: true
    val asrModelId = intent?.getStringExtra(EXTRA_ASR_MODEL_ID)
    ensureChannel()
    startFileProcessingForeground("正在处理测试文件…")
    setPhase(MeetingPhase.Processing)
    _lastEvent.value = TranscriptEvent.Status("正在读取测试文件…")
    stopRequested.set(false)

    stopJob = scope.launch {
      var imported: File? = null
      var prepared: File? = null
      try {
        runCatching {
          check(!audioUri.isNullOrBlank()) { "未选择音频文件" }
          check(runAsr || runDiar) { "请至少开启 ASR 或 Diar" }
          val (file, displayName) = copySelectedAudio(Uri.parse(audioUri))
          imported = file
          _lastEvent.value = TranscriptEvent.Status("测试文件：$displayName")
          Log.i(
            TAG,
            "test file imported name=$displayName bytes=${file.length()} " +
              "asr=$runAsr diar=$runDiar voiceprint=$runVoiceprint",
          )
          _lastEvent.value = TranscriptEvent.Status("正在预处理音频…")
          val workingWav = prepareWorkingWav(file)
          prepared = workingWav
          processWav(
            wav = workingWav,
            runAsr = runAsr,
            runDiar = runDiar,
            runVoiceprint = runVoiceprint,
            audioExportPath = null,
            asrModelId = asrModelId,
          )
        }.onFailure {
          Log.e(TAG, "process test file failed", it)
          _lastEvent.value = TranscriptEvent.Failed(it.message ?: "测试文件处理失败")
        }
      } finally {
        imported?.delete()
        prepared?.delete()
      }
      setPhase(MeetingPhase.Idle)
      stopSelfSafely()
    }
  }

  /** 把选中的 content URI 按流复制到 app cache，不把整段音频读进内存。 */
  private suspend fun copySelectedAudio(uri: Uri): Pair<File, String> = withContext(Dispatchers.IO) {
    val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "音频文件"
    val dir = File(cacheDir, "imports").apply { mkdirs() }
    val file = File(dir, "import-${UUID.randomUUID()}.wav")
    try {
      val input = contentResolver.openInputStream(uri) ?: error("无法读取所选音频文件")
      input.use { source ->
        file.outputStream().use { sink -> source.copyTo(sink) }
      }
      check(file.length() > 0L) { "所选音频文件为空" }
    } catch (t: Throwable) {
      file.delete()
      throw t
    }
    file to displayName
  }

  private fun queryDisplayName(uri: Uri): String? = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
      val index = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
      if (index >= 0 && c.moveToFirst()) c.getString(index) else null
    }
  }.getOrNull()?.takeIf { it.isNotBlank() }

  private fun startFileProcessingForeground(content: String) {
    runCatching {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        buildNotification(content),
        if (Build.VERSION.SDK_INT >= 34) {
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
          0
        },
      )
    }.onFailure {
      Log.e(TAG, "start foreground for file processing failed", it)
    }
  }

  /** 去掉长静音并写入增益，后续识别和导出都把这份文件当作原音频。 */
  private fun prepareWorkingWav(input: File): File {
    val output = File(input.parentFile, input.nameWithoutExtension + ".prep.wav")
    val result = MeetingAudioPreprocessor.prepare(input, output)
    Log.i(
      TAG,
      "音频预处理完成 inputSamples=${result.inputSamples} outputSamples=${result.outputSamples} " +
        "keptRanges=${result.keptRanges} gain=${"%.2f".format(result.gain.gain)} " +
        "speechRms=${"%.4f".format(result.gain.speechRms)} path=${output.absolutePath}",
    )
    return output
  }

  /** 录音与本地测试文件共用的离线流水线。 */
  private suspend fun processWav(
    wav: File,
    runAsr: Boolean,
    runDiar: Boolean,
    runVoiceprint: Boolean,
    audioExportPath: String?,
    asrModelId: String?,
  ) {
    _lastEvent.value = TranscriptEvent.ModelProgress(0.02f, "读取音频…")
    val outputDir = MeetingOutputConfig.load(this).asrOutputDir
    val exporter = AsrResultFileWriter(this, outputDir)
    val bundle = LocalModelProvider(this, allowMissingForDev = false).ensureReady()
    val voiceprintAttribution =
      if (runDiar && runVoiceprint) buildVoiceprintAttribution(bundle) else null
    val meetingId = UUID.randomUUID().toString()
    var asrModelName = ""
    val asrEngine = if (runAsr) {
      val modelsRoot = File(filesDir, "models")
      val catalog = AsrModelCatalog.load(this)
      val selected = catalog.firstOrNull { it.id == asrModelId }
        ?: catalog.firstOrNull { it.isAvailable(modelsRoot) }
        ?: error("ASR 模型配置为空: $asrModelId")
      asrModelName = selected.name
      Log.i(TAG, "ASR 模型选择 id=${selected.id} name=${selected.name} dir=${selected.modelDir}")
      AsrEngineFactory.createOffline(bundle, selected)
    } else {
      FakeOfflineAsrEngine()
    }
    val diarEngine = DiarEngineFactory.createOffline(bundle)
    try {
      val pipeline = DefaultOfflineMeetingPipeline(
        asrEngine = asrEngine,
        diarEngine = diarEngine,
        store = LocalTranscriptStore(this),
        voiceprintAttribution = voiceprintAttribution,
        onAsrResult = { id, deltas ->
          val path = exporter.write(id, deltas)
          Log.i(TAG, "ASR 文本已写入 $path")
        },
        onDiarResult = { id, utterances ->
          val path = exporter.writeDiar(id, utterances)
          Log.i(TAG, "Diar 文本已写入 $path")
        },
      )
      val result = pipeline.transcribe(
        meetingId = meetingId,
        wav = wav,
        onProgress = { fraction, label ->
          _lastEvent.value = TranscriptEvent.ModelProgress(fraction, label)
        },
        runAsr = runAsr,
        runDiar = runDiar,
        runVoiceprint = runVoiceprint,
      )
      val evalRunId = runCatching {
        val run = EvalRun(
          runId = EvalExport.newRunId(filesDir),
          meetingId = meetingId,
          durationSec = result.durationSec,
          runAsr = runAsr,
          runDiar = runDiar,
          asrModel = asrModelName,
          asrDeltas = result.asrDeltas,
          diarTurns = result.diarTurns,
          utterances = result.utterances,
        )
        EvalExport.writeRun(filesDir, run, wav).name
      }.onFailure {
        Log.e(TAG, "保存评测结果失败", it)
      }.getOrNull()
      if (evalRunId != null) {
        Log.i(TAG, "评测结果已写入 eval-runs/$evalRunId")
      }
      if (MeetingInsightTrigger.shouldSummarize(runAsr, result.plainText)) {
        _lastEvent.value = TranscriptEvent.ModelProgress(0.99f, "生成结构化摘要…")
        try {
          val insightState = MeetingInsightAutoSummarizer.summarizeIfEnabled(
            context = this,
            meetingId = meetingId,
            transcript = result.plainText,
            outputDir = outputDir,
          )
          Log.i(TAG, "meeting insight state=$insightState")
        } catch (ce: kotlinx.coroutines.CancellationException) {
          throw ce
        } catch (t: Throwable) {
          Log.e(TAG, "自动总结失败", t)
        }
        runCatching {
          DownloadMeetingEvalSync.sync(this, filesDir, outputDir)
        }.onFailure {
          Log.e(TAG, "写入评测结构化结果失败", it)
        }
      }
      _lastEvent.value = TranscriptEvent.Complete(
        utterances = result.utterances,
        speakerCount = result.utterances.mapNotNull { it.speakerId }.toSet().size,
        transcriptPath = result.transcriptPath,
        audioExportPath = audioExportPath,
        evalRunId = evalRunId,
      )
      Log.i(TAG, "offline complete utt=${result.utterances.size} audioExport=$audioExportPath")
    } finally {
      runCatching { asrEngine.close() }
      runCatching { diarEngine.close() }
    }
  }

  /** 有已登记声纹时才构建标注器，否则返回 null（保持匿名说话人）。 */
  private suspend fun buildVoiceprintAttribution(bundle: ModelBundlePaths): VoiceprintAttribution? {
    val store = LocalVoiceprintStore(this)
    if (store.listNames().isEmpty()) return null
    return VoiceprintAttribution(
      engine = VoiceprintEngineFactory.create(bundle),
      store = store,
    )
  }

  private fun stopSelfSafely() {
    runCatching {
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }
    stopSelf()
  }

  override fun onDestroy() {
    stopRequested.set(true)
    scope.cancel()
    recorder = null
    setPhase(MeetingPhase.Idle)
    super.onDestroy()
  }

  private fun ensureChannel() {
    val mgr = getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(
      CHANNEL_ID,
      getString(R.string.meeting_channel_name),
      NotificationManager.IMPORTANCE_LOW,
    )
    mgr.createNotificationChannel(channel)
  }

  private fun buildNotification(content: String): Notification {
    val pending = PendingIntent.getActivity(
      this,
      0,
      Intent(this, MainActivity::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle(getString(R.string.app_name))
      .setContentText(content)
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentIntent(pending)
      .setOngoing(true)
      .build()
  }

  companion object {
    private const val TAG = "MeetingFgs"
    const val ACTION_START = "com.example.meetingrecording.action.START"
    const val ACTION_STOP = "com.example.meetingrecording.action.STOP"
    const val ACTION_PROCESS_FILE = "com.example.meetingrecording.action.PROCESS_FILE"
    const val ACTION_RENAME = "com.example.meetingrecording.action.RENAME"
    const val ACTION_DIAG_DIAR = "com.example.meetingrecording.action.DIAG_DIAR"
    const val EXTRA_SPEAKER_ID = "speaker_id"
    const val EXTRA_SPEAKER_NAME = "speaker_name"
    const val EXTRA_WAV_NAME = "wav_name"
    const val EXTRA_AUDIO_URI = "audio_uri"
    const val EXTRA_RUN_ASR = "run_asr"
    const val EXTRA_RUN_DIAR = "run_diar"
    const val EXTRA_RUN_VOICEPRINT = "run_voiceprint"
    const val EXTRA_ASR_MODEL_ID = "asr_model_id"
    private const val CHANNEL_ID = "meeting_recording"
    private const val NOTIFICATION_ID = 42

    private val _phase = MutableStateFlow(MeetingPhase.Idle)
    val phase: StateFlow<MeetingPhase> = _phase.asStateFlow()

    /** 兼容：非 Idle 即忙碌（录音或转写中）。 */
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _lastEvent = MutableStateFlow<TranscriptEvent?>(null)
    val lastEvent: StateFlow<TranscriptEvent?> = _lastEvent.asStateFlow()

    private fun setPhase(p: MeetingPhase) {
      _phase.value = p
      _running.value = p != MeetingPhase.Idle
    }

    fun start(context: Context) {
      ContextCompatStartForeground(
        context,
        Intent(context, MeetingForegroundService::class.java).setAction(ACTION_START),
      )
    }

    fun stop(
      context: Context,
      runAsr: Boolean = true,
      runDiar: Boolean = true,
      runVoiceprint: Boolean = true,
      asrModelId: String? = null,
    ) {
      ContextCompatStartForeground(
        context,
        Intent(context, MeetingForegroundService::class.java)
          .setAction(ACTION_STOP)
          .putExtra(EXTRA_RUN_ASR, runAsr)
          .putExtra(EXTRA_RUN_DIAR, runDiar)
          .putExtra(EXTRA_RUN_VOICEPRINT, runVoiceprint)
          .putExtra(EXTRA_ASR_MODEL_ID, asrModelId),
      )
    }

    fun processAudioFile(
      context: Context,
      audioUri: String,
      runAsr: Boolean = true,
      runDiar: Boolean = true,
      runVoiceprint: Boolean = true,
      asrModelId: String? = null,
    ) {
      ContextCompatStartForeground(
        context,
        Intent(context, MeetingForegroundService::class.java)
          .setAction(ACTION_PROCESS_FILE)
          .putExtra(EXTRA_AUDIO_URI, audioUri)
          .putExtra(EXTRA_RUN_ASR, runAsr)
          .putExtra(EXTRA_RUN_DIAR, runDiar)
          .putExtra(EXTRA_RUN_VOICEPRINT, runVoiceprint)
          .putExtra(EXTRA_ASR_MODEL_ID, asrModelId),
      )
    }

    fun rename(context: Context, speakerId: Int, name: String) {
      ContextCompatStartForeground(
        context,
        Intent(context, MeetingForegroundService::class.java)
          .setAction(ACTION_RENAME)
          .putExtra(EXTRA_SPEAKER_ID, speakerId)
          .putExtra(EXTRA_SPEAKER_NAME, name),
      )
    }
  }
}

private fun ContextCompatStartForeground(context: Context, intent: Intent) {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
    context.startForegroundService(intent)
  } else {
    context.startService(intent)
  }
}
