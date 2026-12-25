package com.example.meetingrecording.feature.insight

import android.content.Context

interface AutoSummaryToggleStore {
  fun isAutoSummaryEnabled(): Boolean
  fun setAutoSummaryEnabled(enabled: Boolean)
}

class DeepSeekSettingsStore(context: Context) : AutoSummaryToggleStore {
  private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  override fun isAutoSummaryEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_SUMMARY, false)

  override fun setAutoSummaryEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(KEY_AUTO_SUMMARY, enabled).apply()
  }

  companion object {
    private const val PREFS_NAME = "meeting_insight"
    private const val KEY_AUTO_SUMMARY = "auto_summary_enabled"
  }
}
