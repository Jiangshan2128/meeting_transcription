package com.example.meetingrecording.feature.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InsightFileWriterTest {

  @Test
  fun buildsSummaryFileName() {
    assertEquals("summary-abc123.json", insightFileName("abc123"))
  }

  @Test
  fun sanitizesUnsafeMeetingIdCharacters() {
    assertEquals("summary-a_b.json", insightFileName("a/b"))
    assertEquals("summary-a_b.json", insightFileName("a\\b"))
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsBlankMeetingId() {
    insightFileName("   ")
  }

  @Test
  fun mapsPublicDownloadDirectoryToMediaStoreRelativePath() {
    assertEquals("Download/meeting", publicStorageRelativePath("/sdcard/Download/meeting"))
    assertEquals(
      "Download/meeting",
      publicStorageRelativePath("/storage/emulated/0/Download/meeting/"),
    )
    assertNull(publicStorageRelativePath("/data/data/app/files"))
  }
}
