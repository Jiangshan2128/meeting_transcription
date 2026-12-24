package com.example.meetingrecording.domain.port

interface TranscriptStore {
  suspend fun save(meetingId: String, plainText: String): String
}
