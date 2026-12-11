package com.example.meetingrecording.domain.port

import kotlinx.coroutines.flow.StateFlow
import java.io.File

enum class ModelReadyState {
  Checking,
  Preparing,
  Ready,
  Failed,
}

data class ModelBundlePaths(
  val rootDir: File,
  /** 相对清单 id → 绝对路径 */
  val files: Map<String, File>,
)

/**
 * 模型分发抽象：网络下载到 filesDir（对齐 LiteRT Get-a-model）；可换 AI pack。
 */
interface ModelRepository {
  val state: StateFlow<ModelReadyState>
  val lastError: StateFlow<String?>

  /** 下载/准备进度 0~1 + 文案。 */
  val downloadProgress: StateFlow<Pair<Float, String>>

  /** 确保模型就绪并返回可加载路径；未就绪则抛错。 */
  suspend fun ensureReady(): ModelBundlePaths
}
