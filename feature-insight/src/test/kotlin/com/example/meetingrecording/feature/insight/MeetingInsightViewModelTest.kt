package com.example.meetingrecording.feature.insight

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingInsightViewModelTest {

  private class FakeSettings(var enabled: Boolean) : AutoSummaryToggleStore {
    override fun isAutoSummaryEnabled(): Boolean = enabled
    override fun setAutoSummaryEnabled(enabled: Boolean) {
      this.enabled = enabled
    }
  }

  @Test
  fun exposesStoredToggleAndKeyConfiguredFlag() {
    val vm = MeetingInsightViewModel(
      settings = FakeSettings(enabled = true),
      isApiKeyConfigured = true,
      insightState = MutableStateFlow(MeetingInsightState.Idle),
    )
    assertTrue(vm.autoSummaryEnabled.value)
    assertTrue(vm.isApiKeyConfigured)
  }

  @Test
  fun toggleUpdatesStateAndPersists() {
    val settings = FakeSettings(enabled = false)
    val vm = MeetingInsightViewModel(
      settings = settings,
      isApiKeyConfigured = true,
      insightState = MutableStateFlow(MeetingInsightState.Idle),
    )

    vm.setAutoSummaryEnabled(true)
    assertTrue(vm.autoSummaryEnabled.value)
    assertTrue(settings.enabled)

    vm.setAutoSummaryEnabled(false)
    assertFalse(vm.autoSummaryEnabled.value)
    assertFalse(settings.enabled)
  }

  @Test
  fun exposesSharedSummaryState() {
    val flow = MutableStateFlow<MeetingInsightState>(MeetingInsightState.Idle)
    val vm = MeetingInsightViewModel(
      settings = FakeSettings(enabled = true),
      isApiKeyConfigured = true,
      insightState = flow,
    )
    flow.value = MeetingInsightState.Saved("/Download/meeting/summary-x.json")
    assertEquals(flow.value, vm.insightState.value)
  }
}
