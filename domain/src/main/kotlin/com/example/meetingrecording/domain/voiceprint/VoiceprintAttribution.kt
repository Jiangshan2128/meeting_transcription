package com.example.meetingrecording.domain.voiceprint

import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.PcmWindowSource
import com.example.meetingrecording.domain.port.VoiceprintEngine
import com.example.meetingrecording.domain.port.VoiceprintStore
import kotlin.math.sqrt

/**
 * 声纹标注：把 Diar 的匿名 speakerId 用已登记声纹识别成真实名字。
 * 只依赖 [VoiceprintEngine] / [VoiceprintStore] 两个端口，与具体模型/存储解耦。
 *
 * [labelTurns] 是一次性操作，调用结束后会关闭 [VoiceprintEngine]。
 */
class VoiceprintAttribution(
  private val engine: VoiceprintEngine,
  private val store: VoiceprintStore,
  private val threshold: Float = 0.6f,
  private val minSpeechSec: Float = 0.5f,
  private val maxSpeechSec: Float = 3f,
) {
  /**
   * 对每个 Diar 说话人：取该说话人最长的一段音频（上限 [maxSpeechSec] 秒），提取声纹，
   * 与登记库做余弦比对；超过 [threshold] 则命中。返回 speakerId → 显示名。
   */
  suspend fun labelTurns(
    pcm: PcmWindowSource,
    sampleRate: Int,
    turns: List<SpeakerTurn>,
  ): Map<Int, String> {
    return try {
      val names = store.listNames()
      if (names.isEmpty()) return emptyMap()
      val candidates = names.mapNotNull { name ->
        store.load(name)?.let { name to it }
      }
      if (candidates.isEmpty()) return emptyMap()

      val out = mutableMapOf<Int, String>()
      for (id in turns.map { it.speakerId }.distinct()) {
        val audio = sliceSpeaker(pcm, sampleRate, turns, id)
        if (audio.size < (minSpeechSec * sampleRate).toInt()) continue
        val embedding = engine.extract(audio, sampleRate)
        bestMatch(embedding, candidates)?.let { out[id] = it }
      }
      out
    } finally {
      runCatching { engine.close() }
    }
  }

  private fun bestMatch(
    embedding: FloatArray,
    candidates: List<Pair<String, FloatArray>>,
  ): String? {
    var bestName: String? = null
    var bestScore = -1f
    for ((name, enrolled) in candidates) {
      if (enrolled.size != embedding.size) continue
      val score = cosine(embedding, enrolled)
      if (score > bestScore) {
        bestScore = score
        bestName = name
      }
    }
    return if (bestName != null && bestScore >= threshold) bestName else null
  }

  private fun sliceSpeaker(
    pcm: PcmWindowSource,
    sampleRate: Int,
    turns: List<SpeakerTurn>,
    speakerId: Int,
  ): FloatArray {
    val best = turns
      .filter { it.speakerId == speakerId }
      .maxByOrNull { it.endSec - it.startSec }
      ?: return FloatArray(0)
    val dur = minOf(best.endSec - best.startSec, maxSpeechSec.toDouble())
    val start = (best.startSec * sampleRate).toLong().coerceIn(0L, pcm.sampleCount)
    val end = ((best.startSec + dur) * sampleRate).toLong().coerceIn(start, pcm.sampleCount)
    if (end <= start) return FloatArray(0)
    val out = FloatArray((end - start).toInt())
    pcm.read(start, out)
    return out
  }

  companion object {
    /** 余弦相似度，[-1, 1]。维度不一致抛错。 */
    fun cosine(a: FloatArray, b: FloatArray): Float {
      require(a.size == b.size) { "embedding 维度不一致: ${a.size} vs ${b.size}" }
      var dot = 0.0
      var na = 0.0
      var nb = 0.0
      for (i in a.indices) {
        dot += a[i].toDouble() * b[i]
        na += a[i].toDouble() * a[i]
        nb += b[i].toDouble() * b[i]
      }
      val denom = sqrt(na) * sqrt(nb)
      return if (denom == 0.0) 0f else (dot / denom).toFloat()
    }
  }
}
