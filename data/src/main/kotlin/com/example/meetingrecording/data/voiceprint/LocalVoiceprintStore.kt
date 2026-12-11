package com.example.meetingrecording.data.voiceprint

import android.content.Context
import com.example.meetingrecording.domain.port.VoiceprintStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * 本地声纹登记库：filesDir/voiceprints/<name>.vp（int dim + floats）。
 */
class LocalVoiceprintStore(context: Context) : VoiceprintStore {
  private val dir = File(context.filesDir, "voiceprints")

  override suspend fun listNames(): List<String> = withContext(Dispatchers.IO) {
    if (!dir.isDirectory) return@withContext emptyList()
    dir.listFiles()
      ?.filter { it.isFile && it.extension == "vp" }
      ?.map { it.nameWithoutExtension }
      ?.sorted()
      ?: emptyList()
  }

  override suspend fun save(name: String, embedding: FloatArray) = withContext(Dispatchers.IO) {
    require(embedding.isNotEmpty()) { "声纹向量为空" }
    dir.mkdirs()
    DataOutputStream(FileOutputStream(fileFor(name))).use { out ->
      out.writeInt(embedding.size)
      for (v in embedding) out.writeFloat(v)
    }
  }

  override suspend fun load(name: String): FloatArray? = withContext(Dispatchers.IO) {
    val f = fileFor(name)
    if (!f.isFile) return@withContext null
    DataInputStream(FileInputStream(f)).use { input ->
      val n = input.readInt()
      FloatArray(n) { input.readFloat() }
    }
  }

  override suspend fun delete(name: String) {
    withContext(Dispatchers.IO) { fileFor(name).delete() }
  }

  private fun fileFor(name: String): File {
    val safe = name.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_")
    return File(dir, "$safe.vp")
  }
}
