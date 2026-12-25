package com.example.meetingrecording.eval

import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EvalExportTest {
  @Test
  fun diarTurnsKeepSpeakerAndTimeRange() {
    val text = formatDiarTurns(
      listOf(
        SpeakerTurn(speakerId = 2, startSec = 1.2, endSec = 3.8),
        SpeakerTurn(speakerId = 0, startSec = 4.0, endSec = 5.05),
      ),
    )
    assertEquals("2 1.20 3.80\n0 4.00 5.05\n", text)
  }

  @Test
  fun writeRunCreatesAsrAndDiarPages() {
    val root = Files.createTempDirectory("eval-export").toFile()
    try {
      val run = EvalRun(
        runId = "20261225-133000",
        meetingId = "m1",
        durationSec = 5.0,
        runAsr = true,
        runDiar = true,
        asrModel = "X-ASR",
        asrDeltas = listOf(AsrDelta("你好", 0.1, 1.2, true)),
        diarTurns = listOf(SpeakerTurn(speakerId = 1, startSec = 0.0, endSec = 1.5)),
        utterances = listOf(Utterance(0, "你好", 0.1, 1.2, speakerId = 1)),
      )
      val dir = EvalExport.writeRun(root, run, wav = null)
      assertEquals("20261225-133000", dir.name)
      assertTrue(dir.resolve("asr.html").readText().contains("你好"))
      assertTrue(dir.resolve("diar.html").readText().contains("说话人分段"))
      assertTrue(dir.resolve("report.html").readText().contains("打开 ASR 结果"))
      assertTrue(dir.resolve("report.html").readText().contains("打开 Diar 结果"))
      assertTrue(dir.resolve("report.html").readText().contains("打开结构化结果"))
      assertTrue(dir.resolve("summary.html").readText().contains("尚未生成结构化结果"))
      assertTrue(dir.resolve("report.html").readText().contains("评测指标待定"))
      assertEquals("20261225-133000", EvalExport.latestRunId(root))
      assertEquals(1, EvalExport.runCount(root))
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun attachSummaryWritesStructuredOutputPages() {
    val root = Files.createTempDirectory("eval-summary").toFile()
    try {
      val run = EvalRun(
        runId = "20261225-161200",
        meetingId = "m-insight",
        durationSec = 8.0,
        runAsr = true,
        runDiar = true,
        asrModel = "X-ASR",
        asrDeltas = listOf(AsrDelta("讨论 HDMI 板", 0.1, 1.2, true)),
        diarTurns = emptyList(),
        utterances = emptyList(),
      )
      val dir = EvalExport.writeRun(root, run, wav = null)
      EvalExport.attachSummary(
        dir,
        """
        {
          "schema_version": "1.0",
          "summary": "会议讨论了 HDMI 板改造方案。",
          "action_items": [
            {"id": "a1", "task": "向对方提供两个方案", "owner": "", "deadline": "", "importance": "medium"}
          ],
          "open_questions": [
            {"id": "q1", "text": "电瓶电压是多少", "importance": "medium"}
          ],
          "risks": [
            {"id": "r1", "text": "当前方案被认为太复杂", "importance": "medium"}
          ]
        }
        """.trimIndent(),
      )
      val summaryJson = dir.resolve("summary.json").readText()
      val summaryHtml = dir.resolve("summary.html").readText()
      val reportHtml = dir.resolve("report.html").readText()
      assertTrue(summaryJson.contains("会议讨论了 HDMI 板改造方案。"))
      assertTrue(summaryHtml.contains("会议讨论了 HDMI 板改造方案。"))
      assertTrue(summaryHtml.contains("向对方提供两个方案"))
      assertTrue(summaryHtml.contains("电瓶电压是多少"))
      assertTrue(summaryHtml.contains("当前方案被认为太复杂"))
      assertTrue(summaryHtml.contains("schema_version"))
      assertTrue(reportHtml.contains("已生成"))
      assertTrue(reportHtml.contains("会议讨论了 HDMI 板改造方案。"))
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun summaryFileNameMapsToMeetingId() {
    assertEquals("919e4f98-5d04-4a1f-ac3c-fd8ed2807595", summaryIdOf("summary-919e4f98-5d04-4a1f-ac3c-fd8ed2807595.json"))
    assertEquals("m1", downloadMeetingIdOf("asr-m1.txt"))
    assertEquals("m1", downloadMeetingIdOf("summary-m1.json"))
  }

  @Test
  fun attachSummariesMatchesRunMeetingId() {
    val root = Files.createTempDirectory("eval-attach").toFile()
    try {
      val run = EvalRun(
        runId = "20261225-161159",
        meetingId = "919e4f98-5d04-4a1f-ac3c-fd8ed2807595",
        durationSec = 8.0,
        runAsr = true,
        runDiar = false,
        asrModel = "X-ASR",
        asrDeltas = emptyList(),
        diarTurns = emptyList(),
        utterances = emptyList(),
      )
      EvalExport.writeRun(root, run, wav = null)
      DownloadMeetingEvalSync.attachSummaries(
        root,
        listOf(
          "summary-919e4f98-5d04-4a1f-ac3c-fd8ed2807595.json" to
            """{"schema_version":"1.0","summary":"最终结构化摘要","action_items":[],"open_questions":[],"risks":[]}""",
        ),
      )
      val dir = File(root, "eval-runs/20261225-161159")
      assertTrue(dir.resolve("summary.json").readText().contains("最终结构化摘要"))
      assertTrue(dir.resolve("summary.html").readText().contains("最终结构化摘要"))
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun newRunIdAvoidsOverwritingExistingRun() {
    val root = Files.createTempDirectory("eval-export-id").toFile()
    try {
      val first = EvalExport.newRunId(root)
      File(root, "eval-runs/$first").mkdirs()
      val second = EvalExport.newRunId(root)
      assertTrue(second != first)
    } finally {
      root.deleteRecursively()
    }
  }
}
