package com.example.meetingrecording.domain.fusion

import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Fusion：把 Diar turns 贴到 ASR 文本上（对齐音频时间，非墙钟到达时刻）。
 * 规则默认值来自计划 / PrimeMinutes fusion 思路。
 */
class SpeakerAttribution(
  private val roster: SpeakerRoster,
  private val asrLatencySec: Double = 0.48,
  private val tokenOffsetSec: Double = 0.30,
  private val charDurSec: Double = 0.09,
  private val gapSnapSec: Double = 0.40,
  private val speakerDelaySec: Double = 15.0,
) {
  private val finals = ArrayList<LabeledPiece>()
  private var partial: LabeledPiece? = null
  private var turns: List<SpeakerTurn> = emptyList()
  private var audioSec: Double = 0.0

  data class LabeledPiece(
    val text: String,
    val startSec: Double,
    val endSec: Double,
    val speakerId: Int?,
  )

  fun onAudioSec(sec: Double) {
    audioSec = max(audioSec, sec)
  }

  fun onTurns(snapshot: List<SpeakerTurn>) {
    turns = snapshot.sortedBy { it.startSec }
  }

  fun onAsrDelta(delta: AsrDelta) {
    val correctedStart = (delta.startSec - tokenOffsetSec).coerceAtLeast(0.0)
    val correctedEnd = (delta.endSec - tokenOffsetSec).coerceAtLeast(correctedStart)
    // 若模型时间偏乐观，再用 asrLatency 兜底右端
    val end = max(correctedEnd, correctedStart + asrLatencySec * 0.25)
    val speaker = attributeInterval(correctedStart, end)
    val piece = LabeledPiece(delta.text.trim(), correctedStart, end, speaker)
    if (delta.isFinal) {
      if (piece.text.isNotEmpty()) finals += piece
      partial = null
    } else {
      partial = piece.takeIf { it.text.isNotEmpty() }
    }
  }

  fun snapshot(): Pair<List<Utterance>, Int> {
    // 每次快照都用最新 Diar turns 重贴（含已 stable 的句子）：Diar 很慢时晚到结果仍可回写说话人
    relabelAll()
    val pieces = buildList {
      addAll(finals)
      partial?.let { add(it) }
    }.sortedBy { it.startSec }

    val utterances = pieces.mapIndexed { index, p ->
      Utterance(
        index = index,
        text = p.text,
        startSec = p.startSec,
        endSec = p.endSec,
        speakerId = p.speakerId,
        displayName = roster.displayName(p.speakerId),
      )
    }
    // stable 仅作 UI「已过延迟、较少再闪」的提示，不再禁止回写
    val stable = utterances.count { audioSec - it.endSec >= speakerDelaySec }
    return utterances to stable
  }

  private fun relabelAll() {
    for (i in finals.indices) {
      val p = finals[i]
      val sid = attributeInterval(p.startSec, p.endSec) ?: p.speakerId
      if (sid != p.speakerId) finals[i] = p.copy(speakerId = sid)
    }
    partial = partial?.let { p ->
      val sid = attributeInterval(p.startSec, p.endSec) ?: p.speakerId
      p.copy(speakerId = sid)
    }
  }

  fun renderPlainText(utterances: List<Utterance> = snapshot().first): String {
    return utterances.joinToString("\n") { u ->
      val name = u.displayName ?: roster.displayName(u.speakerId)
      "[$name] ${u.text}"
    }
  }

  private fun attributeInterval(start: Double, end: Double): Int? {
    if (turns.isEmpty()) return null
    val dur = (end - start).coerceAtLeast(1e-3)
    var bestId: Int? = null
    var bestOverlap = 0.0
    for (t in turns) {
      val o = overlap(start, end, t.startSec, t.endSec)
      if (o > bestOverlap) {
        bestOverlap = o
        bestId = t.speakerId
      }
    }
    if (bestOverlap / dur >= 0.15) return bestId

    // 间隙吸附
    val mid = (start + end) / 2.0
    var nearest: SpeakerTurn? = null
    var nearestDist = Double.MAX_VALUE
    for (t in turns) {
      val d = when {
        mid < t.startSec -> t.startSec - mid
        mid > t.endSec -> mid - t.endSec
        else -> 0.0
      }
      if (d < nearestDist) {
        nearestDist = d
        nearest = t
      }
    }
    if (nearest != null && nearestDist <= gapSnapSec) return nearest.speakerId

    // Diar 算力跟不上时：ASR 时间已超过 Diar 前沿，先用最近说话人临时贴标，避免长期「未知」
    val diarEnd = turns.maxOf { it.endSec }
    if (start >= diarEnd - 0.05) {
      return turns.maxBy { it.endSec }.speakerId
    }
    return null
  }

  private fun overlap(a0: Double, a1: Double, b0: Double, b1: Double): Double {
    return max(0.0, min(a1, b1) - max(a0, b0))
  }

  /** 无 token 时间时按码点右对齐估算（供后续精确路径扩展）。 */
  fun estimateCharSpans(text: String, spanStart: Double, spanEnd: Double): List<Pair<Double, Double>> {
    val cps = text.codePoints().toArray()
    if (cps.isEmpty()) return emptyList()
    val total = cps.size * charDurSec
    val alignedStart = max(spanStart, spanEnd - total)
    return cps.indices.map { i ->
      val s = alignedStart + i * charDurSec
      s to min(spanEnd, s + charDurSec)
    }
  }

  fun distanceHint(a: Double, b: Double): Double = abs(a - b)
}
