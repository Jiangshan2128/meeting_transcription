package com.example.meetingrecording.offline

import com.example.meetingrecording.asr.OfflineAsrEngine
import com.example.meetingrecording.audio.PcmWindowSource
import com.example.meetingrecording.diar.OfflineDiarizationEngine
import com.example.meetingrecording.domain.event.Utterance
import com.example.meetingrecording.domain.model.AsrDelta
import com.example.meetingrecording.domain.model.SpeakerTurn
import com.example.meetingrecording.domain.port.TranscriptStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class DefaultOfflineMeetingPipelineTest {

  private class RecordingAsr(private val result: List<AsrDelta>) : OfflineAsrEngine {
    var calls = 0
    override suspend fun transcribe(
      pcm: PcmWindowSource,
      sampleRate: Int,
      onProgress: ((Float, String) -> Unit)?,
    ): List<AsrDelta> {
      calls++
      onProgress?.invoke(0.45f, "fake asr")
      return result
    }

    override fun close() = Unit
  }

  private class RecordingDiar(private val result: List<SpeakerTurn>) : OfflineDiarizationEngine {
    var calls = 0
    override suspend fun diarize(
      pcm: PcmWindowSource,
      sampleRate: Int,
      onProgress: ((Float, String) -> Unit)?,
    ): List<SpeakerTurn> {
      calls++
      onProgress?.invoke(0.90f, "fake diar")
      return result
    }

    override fun close() = Unit
  }

  private class RecordingStore : TranscriptStore {
    var savedText: String? = null
    override suspend fun save(meetingId: String, plainText: String): String {
      savedText = plainText
      return "/tmp/transcript.txt"
    }
  }

  @Test
  fun injectedEnginesDriveAsrAndDiar() = runBlocking {
    val wav = writeWav()
    try {
      val asr = RecordingAsr(listOf(AsrDelta("你好", 0.0, 0.5, isFinal = true)))
      val diar = RecordingDiar(listOf(SpeakerTurn(speakerId = 0, startSec = 0.0, endSec = 1.0)))
      val store = RecordingStore()
      val pipeline = DefaultOfflineMeetingPipeline(asr, diar, store)

      val result = pipeline.transcribe(
        meetingId = "m1",
        wav = wav,
        runAsr = true,
        runDiar = true,
        runVoiceprint = false,
      )

      assertEquals(1, asr.calls)
      assertEquals(1, diar.calls)
      assertEquals(1, result.utterances.size)
      assertEquals("你好", result.utterances[0].text)
      assertEquals(0, result.utterances[0].speakerId)
      assertTrue(store.savedText?.contains("你好") == true)
      assertEquals("/tmp/transcript.txt", result.transcriptPath)
      assertEquals(1, result.asrDeltas.size)
      assertEquals("你好", result.asrDeltas[0].text)
      assertEquals(1, result.diarTurns.size)
      assertEquals(0, result.diarTurns[0].speakerId)
    } finally {
      wav.delete()
    }
  }

  @Test
  fun diarCallbackReceivesFusedUtterancesWithSpeakerIds() = runBlocking {
    val wav = writeWav()
    try {
      val asr = RecordingAsr(listOf(AsrDelta("你好", 0.0, 0.5, isFinal = true)))
      val diar = RecordingDiar(listOf(SpeakerTurn(speakerId = 3, startSec = 0.0, endSec = 1.0)))
      var labeled: List<Utterance>? = null
      val pipeline = DefaultOfflineMeetingPipeline(
        asrEngine = asr,
        diarEngine = diar,
        store = RecordingStore(),
        onDiarResult = { _, utterances -> labeled = utterances },
      )

      pipeline.transcribe(
        meetingId = "m-diar",
        wav = wav,
        runAsr = true,
        runDiar = true,
        runVoiceprint = false,
      )

      assertEquals(1, labeled?.size)
      assertEquals("你好", labeled?.first()?.text)
      assertEquals(3, labeled?.first()?.speakerId)
    } finally {
      wav.delete()
    }
  }

  @Test
  fun disabledAsrSkipsAsrAndUsesDiarOnly() = runBlocking {
    val wav = writeWav()
    try {
      val asr = RecordingAsr(emptyList())
      val diar = RecordingDiar(listOf(SpeakerTurn(speakerId = 2, startSec = 0.0, endSec = 1.0)))
      val pipeline = DefaultOfflineMeetingPipeline(asr, diar, RecordingStore())

      val result = pipeline.transcribe(
        meetingId = "m2",
        wav = wav,
        runAsr = false,
        runDiar = true,
        runVoiceprint = false,
      )

      assertEquals(0, asr.calls)
      assertEquals(1, diar.calls)
      assertEquals(1, result.utterances.size)
      assertEquals(2, result.utterances[0].speakerId)
      assertEquals("0.00–1.00 s", result.utterances[0].text)
      assertTrue(result.asrDeltas.isEmpty())
      assertEquals(1, result.diarTurns.size)
      assertEquals(2, result.diarTurns[0].speakerId)
    } finally {
      wav.delete()
    }
  }

  @Test
  fun disabledDiarSkipsDiarAndKeepsAsrText() = runBlocking {
    val wav = writeWav()
    try {
      val asr = RecordingAsr(listOf(AsrDelta("只有转写", 0.0, 0.5, isFinal = true)))
      val diar = RecordingDiar(emptyList())
      val pipeline = DefaultOfflineMeetingPipeline(asr, diar, RecordingStore())

      val result = pipeline.transcribe(
        meetingId = "m3",
        wav = wav,
        runAsr = true,
        runDiar = false,
        runVoiceprint = false,
      )

      assertEquals(1, asr.calls)
      assertEquals(0, diar.calls)
      assertEquals(1, result.utterances.size)
      assertEquals("只有转写", result.utterances[0].text)
      assertNull(result.utterances[0].speakerId)
      assertEquals(1, result.asrDeltas.size)
      assertTrue(result.diarTurns.isEmpty())
    } finally {
      wav.delete()
    }
  }

  private fun writeWav(): File {
    val samples = ShortArray(16_000)
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + samples.size * 2)
    header.put("WAVE".toByteArray())
    header.put("fmt ".toByteArray())
    header.putInt(16)
    header.putShort(1)
    header.putShort(1)
    header.putInt(16_000)
    header.putInt(16_000 * 2)
    header.putShort(2)
    header.putShort(16)
    header.put("data".toByteArray())
    header.putInt(samples.size * 2)
    val bytes = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put(header.array())
    for (sample in samples) bytes.putShort(sample)
    val file = Files.createTempFile("offline-pipeline", ".wav").toFile()
    file.writeBytes(bytes.array())
    return file
  }
}
