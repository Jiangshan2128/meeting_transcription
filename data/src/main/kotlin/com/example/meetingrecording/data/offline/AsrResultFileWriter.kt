package com.example.meetingrecording.data.offline

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import java.io.File
import java.io.InputStreamReader
import java.util.Locale
import java.util.Properties

/** 从 assets/meeting_output.properties 读取 ASR 文本输出目录。 */
class MeetingOutputConfig(val asrOutputDir: String) {
  companion object {
    private const val ASSET = "meeting_output.properties"
    private const val KEY = "asr_output_dir"
    const val DEFAULT_DIR = "/sdcard/Download/meeting"

    fun load(context: Context): MeetingOutputConfig {
      val props = Properties()
      context.assets.open(ASSET).use { input ->
        InputStreamReader(input, Charsets.UTF_8).use { props.load(it) }
      }
      val dir = props.getProperty(KEY).orEmpty().trim().trimEnd('/', '\\')
      return MeetingOutputConfig(dir.ifEmpty { DEFAULT_DIR })
    }
  }
}

/**
 * 把离线 ASR 的句子写成 UTF-8 文本。
 * 配置目录落在公共存储（如 /sdcard/Download/meeting）时，Android 10 及以上用 MediaStore 创建子目录并写入；
 * 更低版本或非公共路径则直接建目录写文件。
 */
class AsrResultFileWriter(
  private val context: Context,
  private val outputDir: String,
) {
  fun write(meetingId: String, deltas: List<AsrDelta>): String {
    val name = "asr-$meetingId.txt"
    publish(name, "text/plain") { out ->
      out.write(formatAsrTranscript(deltas).toByteArray(Charsets.UTF_8))
    }
    return exportedPath(name)
  }

  /** Diar 结果：每行“文字 - speakerId”。 */
  fun writeDiar(meetingId: String, utterances: List<Utterance>): String {
    val name = "diar-$meetingId.txt"
    publish(name, "text/plain") { out ->
      out.write(formatDiarTranscript(utterances).toByteArray(Charsets.UTF_8))
    }
    return exportedPath(name)
  }

  /** 把已落盘的录音按原文件名复制到输出目录，按块拷贝，不把整段读进堆。 */
  fun copyFile(source: File, displayName: String): String {
    publish(displayName, "audio/wav") { out ->
      source.inputStream().use { input -> input.copyTo(out) }
    }
    return exportedPath(displayName)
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

/** Diar + Fusion 后的逐句结果：每行“文字 - speakerId”；未归属说话人记 -1。空白句略过。 */
internal fun formatDiarTranscript(utterances: List<Utterance>): String {
  return buildString {
    for (utterance in utterances) {
      val text = utterance.text.trim()
      if (text.isEmpty()) continue
      append(text)
      append(" - ")
      append(utterance.speakerId ?: -1)
      append('\n')
    }
  }
}

/** 每句一行：[开始秒-结束秒] 文字。空白句略过。 */
internal fun formatAsrTranscript(deltas: List<AsrDelta>): String {
  return buildString {
    for (delta in deltas) {
      if (delta.text.isBlank()) continue
      append('[')
      append(String.format(Locale.US, "%.2f", delta.startSec))
      append('-')
      append(String.format(Locale.US, "%.2f", delta.endSec))
      append("] ")
      append(delta.text.trim())
      append('\n')
    }
  }
}

/**
 * 把 /sdcard/Download/meeting 这类路径换成 MediaStore 的相对路径 Download/meeting。
 * 不是公共存储根下的路径时返回 null，改走普通文件写入。
 */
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

private val PUBLIC_ROOTS = listOf(
  "/sdcard/",
  "/storage/emulated/0/",
  "/mnt/sdcard/",
)
