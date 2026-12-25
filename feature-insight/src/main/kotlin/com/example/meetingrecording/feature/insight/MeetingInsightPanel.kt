package com.example.meetingrecording.feature.insight

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun MeetingInsightPanel(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val viewModel: MeetingInsightViewModel = viewModel(
    factory = remember(context) { MeetingInsightViewModel.factory(context) },
  )
  val autoSummaryEnabled by viewModel.autoSummaryEnabled.collectAsStateWithLifecycle()
  val insightState by viewModel.insightState.collectAsStateWithLifecycle()

  MeetingInsightPanelContent(
    autoSummaryEnabled = autoSummaryEnabled,
    isApiKeyConfigured = viewModel.isApiKeyConfigured,
    statusText = insightStatusText(insightState),
    onAutoSummaryChange = viewModel::setAutoSummaryEnabled,
    modifier = modifier,
  )
}

@Composable
private fun MeetingInsightPanelContent(
  autoSummaryEnabled: Boolean,
  isApiKeyConfigured: Boolean,
  statusText: String,
  onAutoSummaryChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  Card(modifier = modifier.fillMaxWidth()) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = "会议总结",
        style = MaterialTheme.typography.titleMedium,
      )
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "转写完成后自动生成结构化摘要",
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.weight(1f),
        )
        Switch(
          checked = autoSummaryEnabled && isApiKeyConfigured,
          onCheckedChange = onAutoSummaryChange,
          enabled = isApiKeyConfigured,
        )
      }
      if (!isApiKeyConfigured) {
        Text(
          text = "未配置 DeepSeek API Key，请填写 feature-insight/src/main/assets/deepseek_config.properties。",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }
      Text(
        text = statusText,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
