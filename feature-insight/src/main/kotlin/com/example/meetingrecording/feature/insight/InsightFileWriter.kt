package com.example.meetingrecording.feature.insight

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File

interface MeetingInsightWriter {
  fun write(meetingId: String, insight: MeetingInsight): String
}

/**
 * 把结构化摘要写入公共 Download 目录；不依赖 :data 的输出 writer。
 * Android 10+ 使用 MediaStore，低版本或非公共路径使用文件 API。
 */
class InsightFileWriter(
  private val context: Context,
  private val outputDir: String,
) : MeetingInsightWriter {
  override fun write(meetingId: String, insight: MeetingInsight): String {
    val name = insightFileName(meetingId)
    val body = MeetingInsightJson.encodePretty(insight)
    publish(name, "application/json") { out ->
      out.write(body.toByteArray(Charsets.UTF_8))
    }
    return exportedPath(name)
  }

  private fun exportedPath(fileName: String): String =
    outputDir.trimEnd('/', '\\') + "/" + fileName

  private fun publish(fileName: String, mime: String, body: (java.io.OutputStream) -> Unit) {
    val relative = publicStorageRelativePath(outputDir)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relative != null) {
      writeMediaStore(relative, fileName, mime, body)
    } else {
      writeFile(outputDir, fileName, body)
    }
  }

  private fun writeFile(dirPath: String, fileName: String, body: (java.io.OutputStream) -> Unit) {
    val dir = File(dirPath)
    if (!dir.isDirectory && !dir.mkdirs()) {
      error("无法创建目录 ${dir.absolutePath}")
    }
    File(dir, fileName).outputStream().use(body)
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun writeMediaStore(
    relativePath: String,
    fileName: String,
    mime: String,
    body: (java.io.OutputStream) -> Unit,
  ) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
      put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
      put(MediaStore.MediaColumns.MIME_TYPE, mime)
      put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
      put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val collection = if (
      relativePath == Environment.DIRECTORY_DOWNLOADS ||
      relativePath.startsWith(Environment.DIRECTORY_DOWNLOADS + "/")
    ) {
      MediaStore.Downloads.EXTERNAL_CONTENT_URI
    } else {
      MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
    val uri = resolver.insert(collection, values)
      ?: error("无法在 $relativePath 创建 $fileName")
    try {
      resolver.openOutputStream(uri)?.use(body) ?: error("无法打开 $uri")
    } catch (t: Throwable) {
      resolver.delete(uri, null, null)
      throw t
    }
    val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
    resolver.update(uri, done, null, null)
  }
}

internal fun insightFileName(meetingId: String): String {
  require(meetingId.isNotBlank()) { "meetingId 不能为空" }
  val safe = meetingId.trim().replace(UNSAFE_FILENAME_CHAR, "_")
  return "summary-$safe.json"
}

internal fun publicStorageRelativePath(configuredDir: String): String? {
  val path = configuredDir.trim().replace('\\', '/').trimEnd('/')
  val rest = PUBLIC_ROOTS.firstNotNullOfOrNull { root ->
    if (path.startsWith(root)) path.removePrefix(root) else null
  } ?: return null
  if (rest.isEmpty() || rest.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
    return null
  }
  return rest
}

private val UNSAFE_FILENAME_CHAR = Regex("""[/\\:*?"<>|]""")
private val PUBLIC_ROOTS = listOf(
  "/sdcard/",
  "/storage/emulated/0/",
  "/mnt/sdcard/",
)
