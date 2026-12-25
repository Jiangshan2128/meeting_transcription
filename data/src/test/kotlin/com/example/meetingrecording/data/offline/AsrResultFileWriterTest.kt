package com.example.meetingrecording.data.offline

import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AsrResultFileWriterTest {
  @Test
  fun diarFormatIsTextDashSpeakerId() {
    val text = formatDiarTranscript(
      listOf(
        Utterance(0, " 你好 ", 1.2, 3.8, speakerId = 2),
        Utterance(1, " ", 4.0, 5.0, speakerId = 3),
        Utterance(2, "没有说话人", 6.0, 7.5, speakerId = null),
      ),
    )
    assertEquals("你好 - 2\n没有说话人 - -1\n", text)
  }

  @Test
  fun formatKeepsEachSentenceWithTimeRange() {
    val text = formatAsrTranscript(
      listOf(
        AsrDelta("  你好 ", 1.2, 3.8, true),
        AsrDelta("   ", 4.0, 5.0, true),
        AsrDelta("下一句", 6.0, 7.5, true),
      ),
    )
    assertEquals("[1.20-3.80] 你好\n[6.00-7.50] 下一句\n", text)
  }

  @Test
  fun downloadDirBecomesMediaStoreRelativePath() {
    assertEquals("Download/meeting", publicStorageRelativePath("/sdcard/Download/meeting"))
    assertEquals("Download/meeting", publicStorageRelativePath("/storage/emulated/0/Download/meeting/"))
    assertNull(publicStorageRelativePath("/data/data/app/files"))
  }
}
