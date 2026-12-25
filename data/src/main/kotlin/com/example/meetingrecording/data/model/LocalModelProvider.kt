package com.example.meetingrecording.data.model

import android.content.Context
import android.util.Log
import com.example.meetingrecording.asr.AsrModelCatalog
import com.example.meetingrecording.asr.OfflineAsrBackend
import com.example.meetingrecording.domain.model.ModelArtifact
import com.example.meetingrecording.domain.port.ModelBundlePaths
import com.example.meetingrecording.domain.port.ModelReadyState
import com.example.meetingrecording.domain.port.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * 模型准备：优先复用 `filesDir/models` 已有文件；缺失则按 [ModelManifest] HTTPS 下载。
 * 对齐 Android LiteRT「Get a model」：写入 filesDir、按大小校验、不进 APK。
 */
class LocalModelProvider(
  private val context: Context,
  /** 为 true 时缺文件不抛错（假引擎冒烟）；正式下载场景请 false。 */
  private val allowMissingForDev: Boolean = false,
) : ModelRepository {
  private val modelsRoot = File(context.filesDir, "models")
  private val _state = MutableStateFlow(ModelReadyState.Checking)
  private val _error = MutableStateFlow<String?>(null)
  private val _progress = MutableStateFlow(0f to "检查本地模型…")

  override val state: StateFlow<ModelReadyState> = _state.asStateFlow()
  override val lastError: StateFlow<String?> = _error.asStateFlow()
  override val downloadProgress: StateFlow<Pair<Float, String>> = _progress.asStateFlow()

  override suspend fun ensureReady(): ModelBundlePaths = withContext(Dispatchers.IO) {
    _state.value = ModelReadyState.Preparing
    _error.value = null
    modelsRoot.mkdirs()
    val map = linkedMapOf<String, File>()

    try {
      // 1) Offline X-ASR 归档：配置中的非 X-ASR 模型已就绪时不再强制下载 X-ASR
      val catalog = runCatching { AsrModelCatalog.load(context) }.getOrElse { emptyList() }
      val alternativeAsrReady = catalog.any {
        it.backend != OfflineAsrBackend.XASR && it.isAvailable(modelsRoot)
      }
      if (alternativeAsrReady) {
        Log.i(TAG, "配置中的替代 ASR 模型已就绪，跳过 Offline X-ASR 归档校验/下载")
      } else {
        for (archive in ModelManifest.archives) {
          val membersReady = archive.members.all { memberReady(it) }
          if (!membersReady) {
            val archiveFile = File(modelsRoot, archive.archiveRelativePath)
            publish(0.02f, "准备 Offline ASR 归档…")
            HttpModelDownloader.download(
              urls = archive.downloadUrls,
              dest = archiveFile,
              expectedBytes = archive.expectedArchiveBytes,
            ) { f, msg -> publish(0.02f + 0.35f * f, msg) }
            publish(0.38f, "解压 Offline ASR…")
            TarBz2Extractor.extractMembers(archiveFile, modelsRoot, archive.members)
          }
          for (m in archive.members) {
            map[m.id] = File(modelsRoot, m.relativePath)
          }
        }
      }

      // 2) VAD + Diar 单文件
      val files = ModelManifest.files
      for ((index, artifact) in files.withIndex()) {
        val dest = File(modelsRoot, artifact.relativePath)
        map[artifact.id] = dest
        if (memberReady(artifact)) {
          publish(fileProgress(index, files.size, 1f), "已就绪 ${artifact.relativePath}")
          continue
        }
        if (artifact.downloadUrls.isEmpty()) {
          if (artifact.required && !allowMissingForDev) {
            error("缺少模型且无下载地址: ${artifact.relativePath}")
          }
          continue
        }
        val base = 0.40f
        val span = 0.55f
        val slot = index.toFloat() / files.size.coerceAtLeast(1)
        HttpModelDownloader.download(
          urls = artifact.downloadUrls,
          dest = dest,
          expectedBytes = artifact.expectedBytes,
        ) { f, msg ->
          publish(base + span * (slot + f / files.size), msg)
        }
        if (artifact.sha256.isNotBlank()) {
          val actual = sha256(dest)
          check(actual.equals(artifact.sha256, ignoreCase = true)) {
            "SHA 不匹配: ${artifact.relativePath}"
          }
        }
      }

      val xasrMemberIds = ModelManifest.archives.flatMap { it.members }.map { it.id }.toSet()
      val missing = ModelManifest.artifacts
        .filter { it.required }
        .filterNot { alternativeAsrReady && it.id in xasrMemberIds }
        .filterNot { memberReady(it) }
        .map { it.relativePath }
      if (missing.isNotEmpty() && !allowMissingForDev) {
        error("缺少模型: ${missing.joinToString()}")
      }

      publish(1f, "模型就绪")
      _state.value = ModelReadyState.Ready
      Log.i(TAG, "模型就绪 root=${modelsRoot.absolutePath} files=${map.size}")
      ModelBundlePaths(modelsRoot, map)
    } catch (t: Throwable) {
      _state.value = ModelReadyState.Failed
      _error.value = t.message ?: "模型准备失败"
      Log.e(TAG, "ensureReady failed", t)
      throw t
    }
  }

  private fun memberReady(artifact: ModelArtifact): Boolean {
    val f = File(modelsRoot, artifact.relativePath)
    if (!f.isFile) return false
    return HttpModelDownloader.sizeOk(f.length(), artifact.expectedBytes)
  }

  private fun fileProgress(index: Int, total: Int, local: Float): Float {
    val base = 0.40f
    val span = 0.55f
    return base + span * ((index + local) / total.coerceAtLeast(1))
  }

  private fun publish(fraction: Float, label: String) {
    _progress.value = fraction.coerceIn(0f, 1f) to label
  }

  private fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      val buf = ByteArray(8192)
      while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        digest.update(buf, 0, n)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  companion object {
    private const val TAG = "AdaTest"
  }
}

/** 上架预留：Play On-device AI pack（fast-follow）实现占位。 */
class AiPackModelProvider : ModelRepository {
  private val _state = MutableStateFlow(ModelReadyState.Failed)
  private val _error = MutableStateFlow("AI pack 尚未接入")
  private val _progress = MutableStateFlow(0f to "AI pack 未实现")

  override val state: StateFlow<ModelReadyState> = _state.asStateFlow()
  override val lastError: StateFlow<String?> = _error.asStateFlow()
  override val downloadProgress: StateFlow<Pair<Float, String>> = _progress.asStateFlow()

  override suspend fun ensureReady(): ModelBundlePaths {
    error("AiPackModelProvider 为上架预留，MVP 请使用 LocalModelProvider")
  }
}
