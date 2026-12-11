package com.example.meetingrecording.data.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.example.meetingrecording.domain.model.PcmChunk
import com.example.meetingrecording.domain.port.AudioSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

/** 16 kHz mono float PCM，约 100ms 一片。 */
class AudioRecordSource(
  private val context: Context,
  private val sampleRate: Int = 16_000,
  private val chunkMs: Int = 100,
) : AudioSource {
  override fun stream(): Flow<PcmChunk> = flow {
    val permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
    check(permission == PackageManager.PERMISSION_GRANTED) { "缺少录音权限" }

    val chunkSamples = sampleRate * chunkMs / 1000
    val minBuf = AudioRecord.getMinBufferSize(
      sampleRate,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufferSize = maxOf(minBuf, chunkSamples * 2 * 2)
    val recorder = AudioRecord(
      MediaRecorder.AudioSource.VOICE_RECOGNITION,
      sampleRate,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
      bufferSize,
    )
    check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }

    val shortBuf = ShortArray(chunkSamples)
    var tAbs = 0.0
    try {
      recorder.startRecording()
      while (currentCoroutineContext().isActive) {
        var read = 0
        while (read < chunkSamples && currentCoroutineContext().isActive) {
          val n = recorder.read(shortBuf, read, chunkSamples - read)
          if (n < 0) error("AudioRecord.read 失败: $n")
          read += n
        }
        if (read <= 0) continue
        val floats = FloatArray(read) { i -> shortBuf[i] / 32768f }
        emit(PcmChunk(floats, sampleRate, tAbs))
        tAbs += read.toDouble() / sampleRate
      }
    } finally {
      runCatching { recorder.stop() }
      recorder.release()
    }
  }.flowOn(Dispatchers.IO)
}

/** 无麦时用静音块冒烟。 */
class SilenceAudioSource(
  private val sampleRate: Int = 16_000,
  private val chunkMs: Int = 100,
) : AudioSource {
  override fun stream(): Flow<PcmChunk> = flow {
    val n = sampleRate * chunkMs / 1000
    var t = 0.0
    while (currentCoroutineContext().isActive) {
      emit(PcmChunk(FloatArray(n), sampleRate, t))
      t += chunkMs / 1000.0
      kotlinx.coroutines.delay(chunkMs.toLong())
    }
  }.flowOn(Dispatchers.Default)
}
