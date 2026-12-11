package com.example.meetingrecording.data.offline

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 离线模式专用：只负责把麦克风写成 16 kHz mono 16-bit WAV。
 * 不触碰 ASR/Diar（与在线 AudioRecordSource 扇出解耦）。
 */
class WavPcmRecorder(
  private val context: Context,
  private val sampleRate: Int = 16_000,
) {
  private val recording = AtomicBoolean(false)
  private var job: Job? = null
  private var wavFile: File? = null
  private val dataBytes = AtomicLong(0)
  private val recorderRef = AtomicReference<AudioRecord?>(null)

  val isRecording: Boolean get() = recording.get()

  fun start(scope: CoroutineScope): File {
    check(!recording.get()) { "已在录音" }
    val permission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
    check(permission == PackageManager.PERMISSION_GRANTED) { "缺少录音权限" }

    val dir = File(context.filesDir, "recordings")
    dir.mkdirs()
    val file = File(dir, "meeting-${UUID.randomUUID()}.wav")
    wavFile = file
    dataBytes.set(0)
    writeWavHeader(file, sampleRate, dataBytes = 0)

    recording.set(true)
    job = scope.launch(Dispatchers.IO) {
      val chunkSamples = sampleRate / 10 // 100ms
      val minBuf = AudioRecord.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
      val bufferSize = maxOf(minBuf, chunkSamples * 4)
      val recorder = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferSize,
      )
      check(recorder.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord 初始化失败" }
      recorderRef.set(recorder)
      val shortBuf = ShortArray(chunkSamples)
      try {
        recorder.startRecording()
        Log.i(TAG, "录音开始 ${file.absolutePath}")
        RandomAccessFile(file, "rw").use { raf ->
          raf.seek(44)
          while (isActive && recording.get()) {
            val n = recorder.read(shortBuf, 0, chunkSamples)
            if (n <= 0) {
              if (!recording.get()) break
              continue
            }
            val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) bytes.putShort(shortBuf[i])
            raf.write(bytes.array())
            dataBytes.addAndGet(n * 2L)
          }
        }
      } finally {
        recorderRef.set(null)
        runCatching { recorder.stop() }
        recorder.release()
        writeWavHeader(file, sampleRate, dataBytes.get())
        Log.i(TAG, "录音结束 bytes=${dataBytes.get()} path=${file.absolutePath}")
      }
    }
    return file
  }

  suspend fun stop(): File = withContext(Dispatchers.IO) {
    recording.set(false)
    runCatching { recorderRef.get()?.stop() }
    job?.join()
    job = null
    val file = wavFile ?: error("未开始录音")
    writeWavHeader(file, sampleRate, dataBytes.get())
    file
  }

  companion object {
    private const val TAG = "AdaTest"

    fun writeWavHeader(file: File, sampleRate: Int, dataBytes: Long) {
      val channels = 1
      val bits = 16
      val byteRate = sampleRate * channels * bits / 8
      val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
      header.put("RIFF".toByteArray())
      header.putInt((36 + dataBytes).toInt())
      header.put("WAVE".toByteArray())
      header.put("fmt ".toByteArray())
      header.putInt(16)
      header.putShort(1) // PCM
      header.putShort(channels.toShort())
      header.putInt(sampleRate)
      header.putInt(byteRate)
      header.putShort((channels * bits / 8).toShort())
      header.putShort(bits.toShort())
      header.put("data".toByteArray())
      header.putInt(dataBytes.toInt())
      RandomAccessFile(file, "rw").use { raf ->
        raf.seek(0)
        raf.write(header.array())
      }
    }

    /** 读取本录音器写出的 WAV → float PCM。 */
    fun readWavAsFloatPcm(file: File): FloatArray {
      val bytes = file.readBytes()
      check(bytes.size > 44) { "WAV 太短: ${file.absolutePath}" }
      val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      val dataSize = bytes.size - 44
      val samples = dataSize / 2
      bb.position(44)
      val out = FloatArray(samples)
      for (i in 0 until samples) {
        out[i] = bb.short / 32768f
      }
      return out
    }
  }
}
