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
      assertTrue(dir.resolve("report.html").readText().contains("评测指标待定"))
      assertEquals("20261225-133000", EvalExport.latestRunId(root))
      assertEquals(1, EvalExport.runCount(root))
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
