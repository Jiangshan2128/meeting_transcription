package com.example.meetingrecording.domain.fusion

/** 本场说话人显示名映射；改名不重跑模型。 */
class SpeakerRoster {
  private val names = linkedMapOf<Int, String>()

  fun displayName(speakerId: Int?): String {
    if (speakerId == null) return "未知"
    return names.getOrPut(speakerId) { "说话人${speakerId + 1}" }
  }

  fun rename(speakerId: Int, displayName: String) {
    names[speakerId] = displayName.trim().ifEmpty { "说话人${speakerId + 1}" }
  }

  fun knownIds(): Set<Int> = names.keys

  fun snapshot(): Map<Int, String> = names.toMap()
}
