package com.example.meetingrecording.data.store

import android.content.Context
import com.example.meetingrecording.domain.port.TranscriptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LocalTranscriptStore(context: Context) : TranscriptStore {
  private val dir = File(context.filesDir, "transcripts")

  override suspend fun save(meetingId: String, plainText: String): String = withContext(Dispatchers.IO) {
    dir.mkdirs()
    val file = File(dir, "$meetingId.txt")
    file.writeText(plainText, Charsets.UTF_8)
    file.absolutePath
  }
}
