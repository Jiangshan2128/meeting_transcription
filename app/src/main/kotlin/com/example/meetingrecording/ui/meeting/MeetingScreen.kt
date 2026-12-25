package com.example.meetingrecording.ui.meeting

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.meetingrecording.R
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.port.ModelReadyState
import com.example.meetingrecording.eval.EvalOpenTarget
import com.example.meetingrecording.feature.insight.MeetingInsightPanel
import com.example.meetingrecording.service.MeetingPhase

/** 录制声纹时让用户照着读的固定文本（文本相关登记）。 */
private const val VOICEPRINT_TEXT = "大家好，今天我们来讨论一下项目进展。"

@Composable
fun MeetingRoute(
  modifier: Modifier = Modifier,
  viewModel: MeetingViewModel = viewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val voiceprint by viewModel.voiceprintState.collectAsStateWithLifecycle()
  val asrModels by viewModel.asrModelsState.collectAsStateWithLifecycle()
  val eval by viewModel.evalState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  var pendingStart by remember { mutableStateOf(false) }
  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted && pendingStart) {
      pendingStart = false
      viewModel.startMeeting()
    } else {
      pendingStart = false
    }
  }
  var pendingVoiceprintName by remember { mutableStateOf<String?>(null) }
  val voiceprintPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    val name = pendingVoiceprintName
    pendingVoiceprintName = null
    if (granted && name != null) {
      viewModel.recordVoiceprint(name)
    }
  }
  val audioFilePicker = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument(),
  ) { uri ->
    if (uri != null) {
      viewModel.processAudioFile(uri)
    }
  }

  MeetingScreen(
    state = state,
    onStart = {
      val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      if (granted) {
        viewModel.startMeeting()
      } else {
        pendingStart = true
        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      }
    },
    onStop = viewModel::stopMeeting,
    onPickFile = { audioFilePicker.launch(arrayOf("audio/*")) },
    onRename = viewModel::renameSpeaker,
    onRunAsrChange = viewModel::setRunAsr,
    onRunDiarChange = viewModel::setRunDiar,
    onRunVoiceprintChange = viewModel::setRunVoiceprint,
    onAsrModelSelect = viewModel::selectAsrModel,
    onRetryModels = viewModel::retryPrepareModels,
    onRecordVoiceprint = { name ->
      val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO,
      ) == PackageManager.PERMISSION_GRANTED
      if (granted) {
        viewModel.recordVoiceprint(name)
      } else {
        pendingVoiceprintName = name
        voiceprintPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      }
    },
    voiceprint = voiceprint,
    asrModels = asrModels,
    eval = eval,
    onOpenEval = viewModel::openEvalOnPc,
    modifier = modifier,
  )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingScreen(
  state: MeetingUiState,
  onStart: () -> Unit,
  onStop: () -> Unit,
  onRename: (Int, String) -> Unit,
  onRunAsrChange: (Boolean) -> Unit,
  onRunDiarChange: (Boolean) -> Unit,
  onRunVoiceprintChange: (Boolean) -> Unit,
  onPickFile: () -> Unit,
  onAsrModelSelect: (String) -> Unit = {},
  onRetryModels: () -> Unit = {},
  onRecordVoiceprint: (String) -> Unit = {},
  voiceprint: VoiceprintUiState = VoiceprintUiState(),
  asrModels: AsrModelsUiState = AsrModelsUiState(),
  eval: EvalUiState = EvalUiState(),
  onOpenEval: (EvalOpenTarget) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  var renameTarget by remember { mutableStateOf<Utterance?>(null) }
  var renameText by remember { mutableStateOf("") }
  var voiceprintDialog by remember { mutableStateOf(false) }
  var voiceprintName by remember { mutableStateOf("") }

  Scaffold(
    modifier = modifier,
    topBar = {
      CenterAlignedTopAppBar(
        title = { Text(stringResource(R.string.app_name)) },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.primaryContainer,
          titleContentColor = MaterialTheme.colorScheme.primary,
        ),
      )
    },
  ) { padding ->
    LazyColumn(
      modifier = Modifier
        .padding(padding)
        .fillMaxSize(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      item {
        Column(
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
      Text(
        text = when (state.modelState) {
          ModelReadyState.Checking, ModelReadyState.Preparing ->
            "模型准备中（网络下载到本机 filesDir）…"
          ModelReadyState.Ready -> "模式：离线（可录音或选择 WAV 文件测试）"
          ModelReadyState.Failed -> "模型：失败 ${state.modelError.orEmpty()}"
        },
        style = MaterialTheme.typography.bodyMedium,
      )
      if (state.modelState == ModelReadyState.Checking ||
        state.modelState == ModelReadyState.Preparing
      ) {
        Text(text = state.modelProgressLabel, style = MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(
          progress = { state.modelProgress.coerceIn(0f, 1f) },
          modifier = Modifier.fillMaxWidth(),
        )
      }
      if (state.modelState == ModelReadyState.Failed) {
        Button(onClick = onRetryModels) { Text("重试下载模型") }
      }
      if (state.engineHint.isNotBlank()) {
        Text(text = "引擎：${state.engineHint}", style = MaterialTheme.typography.bodyMedium)
      }
      if (state.usingFake && state.modelState == ModelReadyState.Ready) {
        Text(
          text = "当前 ASR/VAD/Diar 模型文件不完整，无法正常转写。请检查模型目录或重试。",
          modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFFFFF3CD))
            .padding(12.dp),
          style = MaterialTheme.typography.bodyMedium,
          color = Color(0xFF664D03),
        )
      }
      if (asrModels.models.isNotEmpty()) {
        Text(text = "ASR 模型", style = MaterialTheme.typography.titleSmall)
        asrModels.models.forEach { model ->
          val selected = model.id == asrModels.selectedId
          val canSelect = model.available && state.phase == MeetingPhase.Idle
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(8.dp))
              .clickable(enabled = canSelect) { onAsrModelSelect(model.id) }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            RadioButton(
              selected = selected,
              onClick = { onAsrModelSelect(model.id) },
              enabled = canSelect,
            )
            Column(modifier = Modifier.padding(start = 4.dp)) {
              Text(
                text = if (model.available) model.name else "${model.name}（未安装）",
                style = MaterialTheme.typography.bodyLarge,
              )
              Text(
                text = if (model.available) {
                  model.description
                } else {
                  "缺少：" + model.missingFiles.joinToString()
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (model.available) {
                  MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                  MaterialTheme.colorScheme.error
                },
              )
            }
          }
        }
      }
      Text(text = state.status, style = MaterialTheme.typography.bodyLarge)
      PipelineToggle(
        label = "Turn on/off ASR",
        checked = state.runAsr,
        enabled = state.phase != MeetingPhase.Processing,
        onCheckedChange = onRunAsrChange,
      )
      PipelineToggle(
        label = "Turn on/off Diar",
        checked = state.runDiar,
        enabled = state.phase != MeetingPhase.Processing,
        onCheckedChange = onRunDiarChange,
      )
      PipelineToggle(
        label = "Turn on/off Voiceprint",
        checked = state.runVoiceprint,
        enabled = state.phase != MeetingPhase.Processing && state.runDiar,
        onCheckedChange = onRunVoiceprintChange,
      )
      if (state.phase == MeetingPhase.Processing) {
        LinearProgressIndicator(
          progress = { state.progress.coerceIn(0f, 1f) },
          modifier = Modifier.fillMaxWidth(),
        )
      }
      state.transcriptPath?.let {
        Text(text = "已保存：$it", style = MaterialTheme.typography.bodySmall)
      }
      state.audioExportPath?.let {
        Text(text = "录音：$it", style = MaterialTheme.typography.bodySmall)
      }
      if (state.phase == MeetingPhase.Idle && eval.hasHistory) {
        Text(
          text = "评测结果（指标待定，本机 ${eval.runCount} 轮）",
          style = MaterialTheme.typography.titleSmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Button(
            onClick = { onOpenEval(EvalOpenTarget.Index) },
            enabled = !eval.uploading,
          ) { Text(if (eval.uploading) "上传中…" else "上传全部到电脑") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Button(
            onClick = { onOpenEval(EvalOpenTarget.Asr) },
            enabled = !eval.uploading && eval.hasHistory,
          ) { Text("对比 ASR 结果") }
          Button(
            onClick = { onOpenEval(EvalOpenTarget.Diar) },
            enabled = !eval.uploading && eval.hasHistory,
          ) { Text("对比 Diar 结果") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
          Button(
            onClick = { onOpenEval(EvalOpenTarget.Insight) },
            enabled = !eval.uploading && eval.hasHistory,
          ) { Text("对比结构化结果") }
        }
        if (eval.status.isNotBlank()) {
          Text(text = eval.status, style = MaterialTheme.typography.bodySmall)
        }
      }

      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state.phase) {
          MeetingPhase.Recording -> {
            Button(onClick = onStop) { Text("结束会议") }
          }
          MeetingPhase.Processing -> {
            Button(onClick = {}, enabled = false) { Text("转写中…") }
          }
          MeetingPhase.Idle -> {
            Button(
              onClick = onStart,
              enabled = state.modelState == ModelReadyState.Ready,
            ) { Text("开始会议") }
            Button(
              onClick = onPickFile,
              enabled = state.modelState == ModelReadyState.Ready &&
                (state.runAsr || state.runDiar) &&
                !voiceprint.recording,
            ) { Text("选择音频文件") }
          }
        }
      }
      if (state.phase == MeetingPhase.Idle && state.modelState == ModelReadyState.Ready) {
        Text(
          text = "测试文件需为 16 kHz 单声道 16-bit PCM WAV",
          style = MaterialTheme.typography.bodySmall,
        )
      }

      Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
          onClick = {
            voiceprintName = "声纹${voiceprint.names.size + 1}"
            voiceprintDialog = true
          },
          enabled = state.modelState == ModelReadyState.Ready &&
            state.phase == MeetingPhase.Idle &&
            !voiceprint.recording,
        ) {
          Text(if (voiceprint.recording) "录制中…" else "录制声纹")
        }
      }
      if (voiceprint.recording) {
        Text(
          text = "请朗读：$VOICEPRINT_TEXT",
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.primary,
        )
      }
      if (voiceprint.status.isNotBlank()) {
        Text(text = voiceprint.status, style = MaterialTheme.typography.bodyMedium)
      }
      if (voiceprint.names.isNotEmpty()) {
        Text(
          text = "已登记声纹：" + voiceprint.names.joinToString("、"),
          style = MaterialTheme.typography.bodySmall,
        )
      }

      MeetingInsightPanel()

      Text(
        text = when (state.phase) {
          MeetingPhase.Recording -> "录音中…"
          MeetingPhase.Processing -> "正在处理…"
          MeetingPhase.Idle -> if (state.utterances.isEmpty()) "转写结果" else "转写结果（点说话人可改名）"
        },
        style = MaterialTheme.typography.titleMedium,
      )

        }
      }
      itemsIndexed(state.utterances, key = { _, u -> "${u.index}-${u.startSec}" }) { _, u ->
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clickable(enabled = u.speakerId != null) {
                renameTarget = u
                renameText = u.displayName.orEmpty()
              },
          ) {
            val speakerId = u.speakerId
            Text(
              text = u.displayName ?: if (speakerId == null) "未知" else "说话人${speakerId + 1}",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(text = u.text, style = MaterialTheme.typography.bodyLarge)
          }
        }
    }
  }

  renameTarget?.let { target ->
    AlertDialog(
      onDismissRequest = { renameTarget = null },
      title = { Text("重命名说话人") },
      text = {
        OutlinedTextField(
          value = renameText,
          onValueChange = { renameText = it },
          singleLine = true,
          label = { Text("显示名") },
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            val id = target.speakerId
            if (id != null) onRename(id, renameText)
            renameTarget = null
          },
        ) { Text("确定") }
      },
      dismissButton = {
        TextButton(onClick = { renameTarget = null }) { Text("取消") }
      },
    )
  }

  if (voiceprintDialog) {
    AlertDialog(
      onDismissRequest = { voiceprintDialog = false },
      title = { Text("录制声纹") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Text("请朗读下面这段文本：", style = MaterialTheme.typography.bodyMedium)
          Text(
            text = VOICEPRINT_TEXT,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
          )
          OutlinedTextField(
            value = voiceprintName,
            onValueChange = { voiceprintName = it },
            singleLine = true,
            label = { Text("说话人姓名") },
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = {
            val name = voiceprintName.trim().ifEmpty { "声纹${voiceprint.names.size + 1}" }
            voiceprintDialog = false
            onRecordVoiceprint(name)
          },
        ) { Text("开始录制") }
      },
      dismissButton = {
        TextButton(onClick = { voiceprintDialog = false }) { Text("取消") }
      },
    )
  }
}

@Composable
private fun PipelineToggle(
  label: String,
  checked: Boolean,
  enabled: Boolean,
  onCheckedChange: (Boolean) -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text = label, style = MaterialTheme.typography.bodyLarge)
    Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
  }
}
