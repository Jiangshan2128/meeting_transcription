package com.example.meetingrecording.domain.voiceprint

import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.PcmWindowSource
import com.example.meetingrecording.domain.port.VoiceprintEngine
import com.example.meetingrecording.domain.port.VoiceprintStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceprintAttributionTest {

  private class FixedEngine(private val embedding: FloatArray) : VoiceprintEngine {
    override suspend fun extract(samples: FloatArray, sampleRate: Int): FloatArray = embedding
    override fun close() = Unit
  }

  private class MapStore(private val map: Map<String, FloatArray> = emptyMap()) : VoiceprintStore {
    override suspend fun listNames(): List<String> = map.keys.sorted()
    override suspend fun save(name: String, embedding: FloatArray) = Unit
    override suspend fun load(name: String): FloatArray? = map[name]
    override suspend fun delete(name: String) = Unit
  }

  @Test
  fun cosine_sameVector_isOne() {
    val a = floatArrayOf(1f, 2f, 3f)
    assertEquals(1f, VoiceprintAttribution.cosine(a, a), 1e-4f)
  }

  @Test
  fun cosine_orthogonal_isZero() {
    assertEquals(0f, VoiceprintAttribution.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-4f)
  }

  @Test
  fun labelTurns_emptyStore_returnsEmpty() {
    val engine = FixedEngine(floatArrayOf(1f, 0f, 0f))
    val attr = VoiceprintAttribution(engine, MapStore())
    val pcm = source(FloatArray(16_000))
    val turns = listOf(SpeakerTurn(speakerId = 0, startSec = 0.0, endSec = 1.0))
    val result = runBlocking { attr.labelTurns(pcm, 16_000, turns) }
    assertTrue(result.isEmpty())
  }

  @Test
  fun labelTurns_matchesClosestEnrollment() {
    val enrolled = mapOf(
      "张三" to floatArrayOf(1f, 0f, 0f),
      "李四" to floatArrayOf(0f, 1f, 0f),
    )
    val engine = FixedEngine(floatArrayOf(0.9f, 0.1f, 0f))
    val attr = VoiceprintAttribution(engine, MapStore(enrolled))
    val pcm = source(FloatArray(16_000))
    val turns = listOf(SpeakerTurn(speakerId = 0, startSec = 0.0, endSec = 1.0))
    val result = runBlocking { attr.labelTurns(pcm, 16_000, turns) }
    assertEquals("张三", result[0])
  }

  private fun source(samples: FloatArray) = object : PcmWindowSource {
    override val sampleCount: Long = samples.size.toLong()

    override fun read(startSample: Long, dst: FloatArray) {
      dst.fill(0f)
      val start = startSample.toInt()
      if (start >= samples.size) return
      System.arraycopy(samples, start, dst, 0, minOf(dst.size, samples.size - start))
    }
  }
}
