package com.example.meetingrecording.eval

import com.example.meetingrecording.data.offline.formatAsrTranscript
import com.example.meetingrecording.data.offline.formatDiarTranscript
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一轮离线识别的评测材料。指标待定，当前只保存 ASR / Diar 原始结果。 */
data class EvalRun(
  val runId: String,
  val meetingId: String,
  val durationSec: Double,
  val runAsr: Boolean,
  val runDiar: Boolean,
  val asrModel: String,
  val asrDeltas: List<AsrDelta>,
  val diarTurns: List<SpeakerTurn>,
  val utterances: List<Utterance>,
)

object EvalExport {
  const val UPLOAD_PORT = 18766
  const val RUNS_DIR = "eval-runs"

  fun newRunId(rootDir: File? = null): String {
    val base = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    if (rootDir == null) return base
    var id = base
    var n = 2
    while (File(rootDir, "$RUNS_DIR/$id").exists()) {
      id = "$base-$n"
      n++
    }
    return id
  }

  /** 把本轮 ASR、Diar、报告页和音频写到应用目录。 */
  fun writeRun(rootDir: File, run: EvalRun, wav: File?): File {
    val runDir = File(rootDir, "$RUNS_DIR/${run.runId}")
    if (!runDir.exists() && !runDir.mkdirs()) {
      error("无法创建评测目录: ${runDir.absolutePath}")
    }
    File(runDir, "asr.txt").writeText(formatAsrTranscript(run.asrDeltas), Charsets.UTF_8)
    File(runDir, "diar.txt").writeText(formatDiarTurns(run.diarTurns), Charsets.UTF_8)
    File(runDir, "fusion.txt").writeText(formatDiarTranscript(run.utterances), Charsets.UTF_8)
    File(runDir, "results.json").writeText(buildJson(run), Charsets.UTF_8)
    File(runDir, "asr.html").writeText(buildAsrHtml(run), Charsets.UTF_8)
    File(runDir, "diar.html").writeText(buildDiarHtml(run), Charsets.UTF_8)
    val hasAudio = wav != null && wav.isFile
    if (hasAudio) {
      wav.copyTo(File(runDir, "audio.wav"), overwrite = true)
    }
    File(runDir, "report.html").writeText(buildReportHtml(run, hasAudio), Charsets.UTF_8)
    return runDir
  }

  fun listRuns(rootDir: File): List<File> {
    val runsDir = File(rootDir, RUNS_DIR)
    return runsDir.listFiles()
      ?.filter { it.isDirectory && it.name.matches(RUN_ID) }
      ?.sortedBy { it.name }
      .orEmpty()
  }

  fun latestRunId(rootDir: File): String? = listRuns(rootDir).lastOrNull()?.name

  fun runCount(rootDir: File): Int = listRuns(rootDir).size

  fun hasHistory(rootDir: File): Boolean = listRuns(rootDir).isNotEmpty()

  /** 上传本机保存的全部评测结果。调用方需在后台线程执行。 */
  fun uploadAll(rootDir: File, open: EvalOpenTarget = EvalOpenTarget.Index) {
    val runs = listRuns(rootDir)
    if (runs.isEmpty()) {
      error("还没有可上传的评测结果")
    }
    for (runDir in runs) {
      val files = runDir.listFiles()?.filter { it.isFile }.orEmpty()
      if (files.isEmpty()) {
        error("评测目录是空的: ${runDir.name}")
      }
      for (file in files) {
        postFile(runDir.name, file)
      }
    }
    postOpen(open)
  }

  private fun postFile(runId: String, file: File) {
    val url = URL("http://127.0.0.1:$UPLOAD_PORT/eval/$runId/${file.name}")
    val conn = (url.openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      doOutput = true
      connectTimeout = 5000
      readTimeout = 30000
      setRequestProperty("Content-Type", "application/octet-stream")
      setFixedLengthStreamingMode(file.length())
    }
    try {
      file.inputStream().use { input ->
        conn.outputStream.use { output -> input.copyTo(output) }
      }
      val code = conn.responseCode
      if (code !in 200..299) {
        error("上传 ${file.name} 失败: HTTP $code")
      }
    } finally {
      conn.disconnect()
    }
  }

  private fun postOpen(open: EvalOpenTarget) {
    val path = when (open) {
      EvalOpenTarget.Index -> "/eval/done"
      EvalOpenTarget.Asr -> "/eval/open/asr"
      EvalOpenTarget.Diar -> "/eval/open/diar"
    }
    val url = URL("http://127.0.0.1:$UPLOAD_PORT$path")
    val conn = (url.openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      doOutput = true
      connectTimeout = 5000
      readTimeout = 15000
      setFixedLengthStreamingMode(0)
    }
    try {
      conn.outputStream.close()
      val code = conn.responseCode
      if (code !in 200..299) {
        error("通知电脑打开评测结果失败: HTTP $code")
      }
    } finally {
      conn.disconnect()
    }
  }

  private fun buildJson(run: EvalRun): String {
    val asr = run.asrDeltas.joinToString(",\n") { delta ->
      """
      |    {
      |      "startSec": ${"%.3f".format(Locale.US, delta.startSec)},
      |      "endSec": ${"%.3f".format(Locale.US, delta.endSec)},
      |      "text": ${jsonString(delta.text)}
      |    }
      """.trimMargin()
    }
    val turns = run.diarTurns.joinToString(",\n") { turn ->
      """
      |    {
      |      "speakerId": ${turn.speakerId},
      |      "startSec": ${"%.3f".format(Locale.US, turn.startSec)},
      |      "endSec": ${"%.3f".format(Locale.US, turn.endSec)}
      |    }
      """.trimMargin()
    }
    return """
      |{
      |  "runId": ${jsonString(run.runId)},
      |  "meetingId": ${jsonString(run.meetingId)},
      |  "durationSec": ${"%.3f".format(Locale.US, run.durationSec)},
      |  "runAsr": ${run.runAsr},
      |  "runDiar": ${run.runDiar},
      |  "asrModel": ${jsonString(run.asrModel)},
      |  "metrics": null,
      |  "metricsNote": "评测指标待定",
      |  "asr": [
      |$asr
      |  ],
      |  "turns": [
      |$turns
      |  ]
      |}
      |
    """.trimMargin()
  }

  private fun buildReportHtml(run: EvalRun, hasAudio: Boolean): String {
    val asrState = if (run.runAsr) "已运行，${run.asrDeltas.size} 句" else "本次未运行"
    val diarState = when {
      !run.runDiar -> "本次未运行"
      run.diarTurns.isNotEmpty() -> "已运行，${run.diarTurns.size} 段"
      else -> "已运行，${run.utterances.size} 句融合结果"
    }
    val audio = if (hasAudio) {
      """<div class="meta"><audio controls preload="none" src="audio.wav"></audio></div>"""
    } else {
      ""
    }
    return page(
      title = "评测 — ${run.runId}",
      body = """
        |  <div class="meta"><a href="../index.html">全部结果</a> &nbsp;·&nbsp; <a href="../asr-compare.html">对比全部 ASR</a> &nbsp;·&nbsp; <a href="../diar-compare.html">对比全部 Diar</a></div>
        |  <h1>评测 — ${html(run.runId)}</h1>
        |  <div class="meta">会议 ${html(run.meetingId)} &nbsp;·&nbsp; 时长 ${"%.2f".format(Locale.US, run.durationSec)} s</div>
        |  <div class="meta">ASR 模型 ${html(run.asrModel.ifBlank { "—" })}</div>
        |  <div class="prompt">评测指标待定。当前可打开本轮 ASR 结果和 Diar 结果。</div>
        |  $audio
        |  <table>
        |    <thead>
        |      <tr><th>结果</th><th>状态</th><th>打开</th></tr>
        |    </thead>
        |    <tbody>
        |      <tr>
        |        <td>ASR</td>
        |        <td>${html(asrState)}</td>
        |        <td><a href="asr.html">打开 ASR 结果</a></td>
        |      </tr>
        |      <tr>
        |        <td>Diar</td>
        |        <td>${html(diarState)}</td>
        |        <td><a href="diar.html">打开 Diar 结果</a></td>
        |      </tr>
        |    </tbody>
        |  </table>
      """.trimMargin(),
    )
  }

  private fun buildAsrHtml(run: EvalRun): String {
    val rows = if (!run.runAsr) {
      """<tr><td colspan="3">本次未运行 ASR</td></tr>"""
    } else if (run.asrDeltas.none { it.text.isNotBlank() }) {
      """<tr><td colspan="3">没有 ASR 句子</td></tr>"""
    } else {
      run.asrDeltas.filter { it.text.isNotBlank() }.joinToString("\n") { delta ->
        """
        |      <tr>
        |        <td class="num">${"%.2f".format(Locale.US, delta.startSec)}</td>
        |        <td class="num">${"%.2f".format(Locale.US, delta.endSec)}</td>
        |        <td>${html(delta.text.trim())}</td>
        |      </tr>
        """.trimMargin()
      }
    }
    return page(
      title = "ASR — ${run.runId}",
      body = """
        |  <div class="meta"><a href="../index.html">全部结果</a> &nbsp;·&nbsp; <a href="../asr-compare.html">对比全部 ASR</a> &nbsp;·&nbsp; <a href="report.html">返回评测页</a> &nbsp;·&nbsp; <a href="asr.txt">asr.txt</a></div>
        |  <h1>ASR 结果 — ${html(run.runId)}</h1>
        |  <div class="meta">评测指标待定。下面是本轮 ASR 逐句文本。</div>
        |  <table>
        |    <thead>
        |      <tr><th>开始 (s)</th><th>结束 (s)</th><th>文字</th></tr>
        |    </thead>
        |    <tbody>
        |$rows
        |    </tbody>
        |  </table>
      """.trimMargin(),
    )
  }

  private fun buildDiarHtml(run: EvalRun): String {
    val turnRows = if (!run.runDiar) {
      """<tr><td colspan="4">本次未运行 Diar</td></tr>"""
    } else if (run.diarTurns.isEmpty()) {
      """<tr><td colspan="4">没有说话人分段</td></tr>"""
    } else {
      run.diarTurns.joinToString("\n") { turn ->
        val dur = (turn.endSec - turn.startSec).coerceAtLeast(0.0)
        """
        |      <tr>
        |        <td class="num">${turn.speakerId}</td>
        |        <td class="num">${"%.2f".format(Locale.US, turn.startSec)}</td>
        |        <td class="num">${"%.2f".format(Locale.US, turn.endSec)}</td>
        |        <td class="num">${"%.2f".format(Locale.US, dur)}</td>
        |      </tr>
        """.trimMargin()
      }
    }
    val fusionRows = if (run.utterances.none { it.text.isNotBlank() }) {
      """<tr><td colspan="2">没有融合句子</td></tr>"""
    } else {
      run.utterances.filter { it.text.isNotBlank() }.joinToString("\n") { utterance ->
        """
        |      <tr>
        |        <td>${html(utterance.text.trim())}</td>
        |        <td class="num">${utterance.speakerId ?: -1}</td>
        |      </tr>
        """.trimMargin()
      }
    }
    return page(
      title = "Diar — ${run.runId}",
      body = """
        |  <div class="meta"><a href="../index.html">全部结果</a> &nbsp;·&nbsp; <a href="../diar-compare.html">对比全部 Diar</a> &nbsp;·&nbsp; <a href="report.html">返回评测页</a> &nbsp;·&nbsp; <a href="diar.txt">diar.txt</a> &nbsp;·&nbsp; <a href="fusion.txt">fusion.txt</a></div>
        |  <h1>Diar 结果 — ${html(run.runId)}</h1>
        |  <div class="meta">评测指标待定。下面是本轮说话人分段，以及融合后的逐句归属。</div>
        |  <h2>说话人分段</h2>
        |  <table>
        |    <thead>
        |      <tr><th>说话人</th><th>开始 (s)</th><th>结束 (s)</th><th>时长 (s)</th></tr>
        |    </thead>
        |    <tbody>
        |$turnRows
        |    </tbody>
        |  </table>
        |  <h2>融合结果</h2>
        |  <table>
        |    <thead>
        |      <tr><th>文字</th><th>speakerId</th></tr>
        |    </thead>
        |    <tbody>
        |$fusionRows
        |    </tbody>
        |  </table>
      """.trimMargin(),
    )
  }

  private fun page(title: String, body: String): String {
    return """
      |<!doctype html>
      |<html lang="zh-CN">
      |<head>
      |  <meta charset="utf-8">
      |  <meta name="viewport" content="width=device-width, initial-scale=1">
      |  <title>${html(title)}</title>
      |  <style>
      |    :root { color-scheme: dark; --bg:#1a1a1a; --panel:#242424; --text:#e0e0e0; --muted:#888; --num:#cfc; --border:#333; --th:#2c2c2c; }
      |    body { font-family: ui-monospace, Consolas, monospace; background: var(--bg); color: var(--text); margin: 0; padding: 1.5rem 2rem 3rem; }
      |    h1 { font-size: 1.4em; margin-top: 0; }
      |    h2 { font-size: 1.1em; margin: 1.4rem 0 0.6rem; }
      |    .meta { color: var(--muted); font-size: 0.9em; margin: 0.3rem 0; }
      |    .prompt { background: var(--panel); border: 1px solid var(--border); border-radius: 10px; padding: 1rem 1.2rem; margin: 1rem 0 1.4rem; }
      |    table { border-collapse: collapse; width: 100%; font-size: 0.92em; margin-bottom: 1rem; }
      |    th, td { padding: 8px 10px; text-align: left; border-bottom: 1px solid var(--border); vertical-align: middle; }
      |    th { background: var(--th); white-space: nowrap; }
      |    td.num { text-align: right; font-variant-numeric: tabular-nums; color: var(--num); }
      |    audio { width: 280px; }
      |    a { color: #6cf; }
      |  </style>
      |</head>
      |<body>
      |$body
      |</body>
      |</html>
      |
    """.trimMargin()
  }

  private fun jsonString(value: String): String {
    val escaped = value
      .replace("\\", "\\\\")
      .replace("\"", "\\\"")
      .replace("\n", "\\n")
      .replace("\r", "\\r")
    return "\"$escaped\""
  }

  private fun html(value: String): String {
    return value
      .replace("&", "&amp;")
      .replace("<", "&lt;")
      .replace(">", "&gt;")
      .replace("\"", "&quot;")
  }

  private val RUN_ID = Regex("\\d{8}-\\d{6}(-\\d+)?")
}

/** 上传完成后电脑要打开的页面。打开 ASR / Diar 时展示设备上全部轮次，便于对比。 */
sealed interface EvalOpenTarget {
  data object Index : EvalOpenTarget
  data object Asr : EvalOpenTarget
  data object Diar : EvalOpenTarget
}

/** Diar 原始分段：每行 speakerId startSec endSec。 */
internal fun formatDiarTurns(turns: List<SpeakerTurn>): String {
  return buildString {
    for (turn in turns) {
      append(turn.speakerId)
      append(' ')
      append(String.format(Locale.US, "%.2f", turn.startSec))
      append(' ')
      append(String.format(Locale.US, "%.2f", turn.endSec))
      append('\n')
    }
  }
}
