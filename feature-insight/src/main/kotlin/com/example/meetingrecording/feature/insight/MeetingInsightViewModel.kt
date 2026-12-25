package com.example.meetingrecording.feature.insight

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class MeetingInsightViewModel(
  private val settings: AutoSummaryToggleStore,
  val isApiKeyConfigured: Boolean,
  insightState: StateFlow<MeetingInsightState>,
) : ViewModel() {
  private val _autoSummaryEnabled = MutableStateFlow(settings.isAutoSummaryEnabled())
  val autoSummaryEnabled: StateFlow<Boolean> = _autoSummaryEnabled.asStateFlow()
  val insightState: StateFlow<MeetingInsightState> = insightState

  fun setAutoSummaryEnabled(enabled: Boolean) {
    _autoSummaryEnabled.value = enabled
    settings.setAutoSummaryEnabled(enabled)
  }

  companion object {
    fun factory(context: Context): ViewModelProvider.Factory {
      val appContext = context.applicationContext
      return object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
          return MeetingInsightViewModel(
            settings = DeepSeekSettingsStore(appContext),
            isApiKeyConfigured = DeepSeekConfig.load(appContext).isConfigured,
            insightState = MeetingInsightAutoSummarizer.state,
          ) as T
        }
      }
    }
  }
}
