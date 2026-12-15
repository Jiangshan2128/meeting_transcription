package com.example.meetingrecording.data.offline

import com.example.meetingrecording.domain.model.AsrDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AsrResultFileWriterTest {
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
