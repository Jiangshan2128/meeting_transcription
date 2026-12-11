package com.example.meetingrecording.data.voiceprint

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 声纹专用短录音：录制固定时长 → 16 kHz mono float PCM。
 * 与会议录音（WavPcmRecorder）解耦，不写 WAV 文件。
 */
class VoiceprintRecorder(private val sampleRate: Int = 16_000) {
  suspend fun record(durationSec: Float = 3f): FloatArray = withContext(Dispatchers.IO) {
    require(durationSec > 0f) { "录音时长必须 > 0" }
    val chunkSamples = sampleRate / 10
    val minBuf = AudioRecord.getMinBufferSize(
      sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufferSize = maxOf(minBuf, chunkSamples * 4)
    val recorder = AudioRecord(
      MediaRecorder.AudioSource.VOICE_RECOGNITION,
      sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize,
    )
    check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }
    val totalSamples = (durationSec * sampleRate).toInt()
    val shortBuf = ShortArray(chunkSamples)
    val out = ArrayList<Float>(totalSamples)
    try {
      recorder.startRecording()
      while (out.size < totalSamples) {
        val n = recorder.read(shortBuf, 0, minOf(chunkSamples, totalSamples - out.size))
        if (n <= 0) continue
        for (i in 0 until n) out += shortBuf[i] / 32768f
      }
      FloatArray(out.size) { out[it] }
    } finally {
      runCatching { recorder.stop() }
      recorder.release()
    }
  }
}
