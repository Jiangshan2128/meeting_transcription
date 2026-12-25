package com.example.meetingrecording.eval

import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.example.meetingrecording.data.offline.publicStorageRelativePath
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把 /sdcard/Download/meeting 里已保存的 asr-*.txt / diar-*.txt
 * 导入应用内 eval-runs，并把 summary-*.json 附到对应轮次，
 * 这样上传时能带上历史每一轮结果和最终结构化输出。
 */
object DownloadMeetingEvalSync {
  fun sync(context: Context, rootDir: File, outputDir: String): Int {
    val files = listResultFiles(context, outputDir)
    if (files.isEmpty()) return 0
    val existing = existingMeetingIds(rootDir)
    val grouped = linkedMapOf<String, MutableList<DownloadResultFile>>()
    for (file in files) {
      val meetingId = meetingIdOf(file.name) ?: continue
      grouped.getOrPut(meetingId) { mutableListOf() }.add(file)
    }
    var imported = 0
    for ((meetingId, group) in grouped) {
      if (meetingId in existing) continue
      val asrText = group.firstOrNull { it.name.startsWith("asr-") }?.text.orEmpty()
      val diarText = group.firstOrNull { it.name.startsWith("diar-") }?.text.orEmpty()
      if (asrText.isBlank() && diarText.isBlank()) continue
      val mtime = group.maxOf { it.modifiedMs }
      val run = EvalRun(
        runId = runIdFromTime(rootDir, mtime),
        meetingId = meetingId,
        durationSec = parseAsrTranscript(asrText).maxOfOrNull { it.endSec } ?: 0.0,
        runAsr = asrText.isNotBlank(),
        runDiar = diarText.isNotBlank(),
        asrModel = "历史结果",
        asrDeltas = parseAsrTranscript(asrText),
        diarTurns = emptyList(),
        utterances = parseFusionTranscript(diarText),
      )
      EvalExport.writeRun(rootDir, run, wav = null)
      imported++
    }
    attachSummariesFromDownload(rootDir, files)
    return imported
  }

  /** 按 meetingId 把 Download 里的结构化摘要写入已有评测目录。 */
  fun attachSummaries(rootDir: File, files: List<Pair<String, String>>) {
    val summaries = files.mapNotNull { (name, text) ->
      val meetingId = summaryIdOf(name) ?: return@mapNotNull null
      meetingId to text
    }.toMap()
    if (summaries.isEmpty()) return
    for (runDir in EvalExport.listRuns(rootDir)) {
      val json = File(runDir, "results.json")
      if (!json.isFile) continue
      val meetingId = MEETING_ID.find(json.readText())?.groupValues?.get(1) ?: continue
      val summary = summaries[meetingId] ?: summaries[safeMeetingId(meetingId)] ?: continue
      EvalExport.attachSummary(runDir, summary)
    }
  }

  private fun attachSummariesFromDownload(rootDir: File, files: List<DownloadResultFile>) {
    attachSummaries(rootDir, files.map { it.name to it.text })
  }

  private fun existingMeetingIds(rootDir: File): Set<String> {
    return EvalExport.listRuns(rootDir).mapNotNull { dir ->
      val json = File(dir, "results.json")
      if (!json.isFile) return@mapNotNull null
      MEETING_ID.find(json.readText())?.groupValues?.get(1)
    }.toSet()
  }

  private fun runIdFromTime(rootDir: File, modifiedMs: Long): String {
    val base = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(modifiedMs))
    var id = base
    var n = 2
    while (File(rootDir, "${EvalExport.RUNS_DIR}/$id").exists()) {
      id = "$base-$n"
      n++
    }
    return id
  }

  private fun listResultFiles(context: Context, outputDir: String): List<DownloadResultFile> {
    val fromStore = listFromMediaStore(context, outputDir)
    val fromDir = listFromDirectory(outputDir)
    if (fromStore.isEmpty()) return fromDir
    val names = fromStore.map { it.name }.toHashSet()
    return fromStore + fromDir.filter { it.name !in names }
  }

  private fun listFromMediaStore(context: Context, outputDir: String): List<DownloadResultFile> {
    val relative = publicStorageRelativePath(outputDir) ?: return emptyList()
    val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      MediaStore.Downloads.EXTERNAL_CONTENT_URI
    } else {
      return emptyList()
    }
    val projection = arrayOf(
      MediaStore.MediaColumns._ID,
      MediaStore.MediaColumns.DISPLAY_NAME,
      MediaStore.MediaColumns.DATE_MODIFIED,
      MediaStore.MediaColumns.RELATIVE_PATH,
    )
    val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? OR ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
    val args = arrayOf(relative, "$relative/")
    val out = ArrayList<DownloadResultFile>()
    context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
      val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
      val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
      val timeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
      while (cursor.moveToNext()) {
        val name = cursor.getString(nameIdx) ?: continue
        if (downloadMeetingIdOf(name) == null) continue
        val uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI.buildUpon()
          .appendPath(cursor.getLong(idIdx).toString())
          .build()
        val text = context.contentResolver.openInputStream(uri)?.use { input ->
          input.readBytes().toString(Charsets.UTF_8)
        }.orEmpty()
        val modifiedMs = cursor.getLong(timeIdx) * 1000L
        out += DownloadResultFile(name, text, modifiedMs)
      }
    }
    return out
  }

  private fun listFromDirectory(outputDir: String): List<DownloadResultFile> {
    val dir = File(outputDir)
    val files = dir.listFiles() ?: return emptyList()
    return files.mapNotNull { file ->
      if (!file.isFile || downloadMeetingIdOf(file.name) == null) return@mapNotNull null
      DownloadResultFile(file.name, file.readText(Charsets.UTF_8), file.lastModified())
    }
  }

  private data class DownloadResultFile(
    val name: String,
    val text: String,
    val modifiedMs: Long,
  )

  private val MEETING_ID = Regex("\"meetingId\"\\s*:\\s*\"([^\"]+)\"")
}

internal fun meetingIdOf(fileName: String): String? {
  val match = RESULT_FILE.matchEntire(fileName) ?: return null
  return match.groupValues[2]
}

internal fun summaryIdOf(fileName: String): String? {
  val match = SUMMARY_FILE.matchEntire(fileName) ?: return null
  return match.groupValues[1]
}

internal fun downloadMeetingIdOf(fileName: String): String? {
  return meetingIdOf(fileName) ?: summaryIdOf(fileName)
}

internal fun safeMeetingId(meetingId: String): String {
  return meetingId.trim().replace(UNSAFE_FILENAME_CHAR, "_")
}

internal fun parseAsrTranscript(text: String): List<AsrDelta> {
  return text.lineSequence().mapNotNull { raw ->
    val line = raw.trim()
    if (line.isEmpty()) return@mapNotNull null
    val match = ASR_LINE.matchEntire(line) ?: return@mapNotNull AsrDelta(line, 0.0, 0.0, true)
    AsrDelta(
      text = match.groupValues[3].trim(),
      startSec = match.groupValues[1].toDouble(),
      endSec = match.groupValues[2].toDouble(),
      isFinal = true,
    )
  }.toList()
}

internal fun parseFusionTranscript(text: String): List<Utterance> {
  return text.lineSequence().mapIndexedNotNull { index, raw ->
    val line = raw.trim()
    if (line.isEmpty()) return@mapIndexedNotNull null
    val split = line.lastIndexOf(" - ")
    val spoken = if (split >= 0) line.substring(0, split).trim() else line
    val speaker = if (split >= 0) line.substring(split + 3).trim().toIntOrNull() else null
    Utterance(
      index = index,
      text = spoken,
      startSec = 0.0,
      endSec = 0.0,
      speakerId = speaker?.takeIf { it >= 0 },
    )
  }.toList()
}

private val RESULT_FILE = Regex("^(asr|diar)-(.+)\\.txt$")
private val SUMMARY_FILE = Regex("^summary-(.+)\\.json$")
private val ASR_LINE = Regex("""^\[(\d+(?:\.\d+)?)-(\d+(?:\.\d+)?)\]\s*(.*)$""")
private val UNSAFE_FILENAME_CHAR = Regex("""[/\\:*?"<>|]""")
