package com.example.meetingrecording.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class AsrTextSanitizerTest {

  @Test
  fun removesFireRedSpecialTokens() {
    assertEquals("", sanitizeAsrText("<sil>"))
    assertEquals("你好 世界", sanitizeAsrText("你好 <sil> 世界"))
    assertEquals("测试", sanitizeAsrText("<zh><unk>测试</eos>"))
  }

  @Test
  fun collapsesExtraWhitespace() {
    assertEquals("hello world", sanitizeAsrText("  hello   world  "))
    assertEquals("你好", sanitizeAsrText("你好\n"))
  }
}
