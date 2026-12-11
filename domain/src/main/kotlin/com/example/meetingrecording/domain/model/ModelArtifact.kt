package com.example.meetingrecording.domain.model

/**
 * 可下载模型条目。对齐 Android LiteRT「Get a model」约定：
 * URL 形如 `https://huggingface.co/<repo>/resolve/main/<file>`（或其它 HTTPS 源），
 * 落盘到 filesDir，下载后按 [expectedBytes] 校验，禁止打进 APK/assets。
 */
data class ModelArtifact(
  val id: String,
  /** 相对 models 根目录的最终文件路径 */
  val relativePath: String,
  val sha256: String = "",
  val required: Boolean = true,
  /** 主源 + 镜像，按序尝试 */
  val downloadUrls: List<String> = emptyList(),
  /** 期望字节数；>0 时下载后校验（允许 ±0.5% 或完全相等） */
  val expectedBytes: Long = 0L,
)

/**
 * 归档下载：先下到 [archiveRelativePath]，再解出 [members]。
 * 用于 sherpa offline 四件套（官方只发 tar.bz2）。
 */
data class ModelArchive(
  val id: String,
  val archiveRelativePath: String,
  val downloadUrls: List<String>,
  val expectedArchiveBytes: Long,
  val members: List<ModelArtifact>,
)
