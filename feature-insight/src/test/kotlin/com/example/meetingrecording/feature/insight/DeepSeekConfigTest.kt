package com.example.meetingrecording.feature.insight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepSeekConfigTest {

  @Test
  fun parsesApiKeyAndTrimsWhitespace() {
    val config = DeepSeekConfig.parse("apiKey=  sk-test-key  \n")
    assertEquals("sk-test-key", config.apiKey)
    assertTrue(config.isConfigured)
  }

  @Test
  fun blankOrMissingKeyIsNotConfigured() {
    assertFalse(DeepSeekConfig.parse("apiKey=   \n").isConfigured)
    assertFalse(DeepSeekConfig.parse("other=value\n").isConfigured)
    assertFalse(DeepSeekConfig.parse("").isConfigured)
  }

  @Test
  fun ignoresCommentsAndUnrelatedProperties() {
    val config = DeepSeekConfig.parse(
      """
      # local secret
      apiKey=sk-abc
      model=deepseek-chat
      """.trimIndent(),
    )
    assertEquals("sk-abc", config.apiKey)
    assertTrue(config.isConfigured)
  }
}
