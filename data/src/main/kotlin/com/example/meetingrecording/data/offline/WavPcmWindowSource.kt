package com.example.meetingrecording.data.offline

import com.example.meetingrecording.domain.port.PcmWindowSource
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 16 kHz mono 16-bit PCM WAV 的只读窗口读取器。
 * 只按 [read] 的请求定位并转换当前窗口的采样；不把整段 WAV 读成 byte[] 或 FloatArray。
 */
class WavPcmWindowSource(file: File) : PcmWindowSource, Closeable {
  private val dataOffset: Long
  private val raf: RandomAccessFile
  private val byteBuf = ByteArray(CHUNK_SAMPLES * 2)
  private val shortBuf = ShortArray(CHUNK_SAMPLES)

  override val sampleCount: Long

  init {
    check(file.isFile) { "WAV 不存在: ${file.absolutePath}" }
    val fileLength = file.length()
    val r = RandomAccessFile(file, "r")
    var offset = -1L
    var dataBytes = 0L
    var audioFormat = 0
    var channels = 0
    var sampleRate = 0
    var bits = 0
    try {
      check(fileLength >= 12) { "WAV 太短: ${file.absolutePath}" }
      val head = ByteArray(12)
      r.readFully(head)
      check(String(head, 0, 4, Charsets.US_ASCII) == "RIFF" && String(head, 8, 4, Charsets.US_ASCII) == "WAVE") {
        "不是 WAV 文件: ${file.absolutePath}"
      }
      var pos = 12L
      val chunkHead = ByteArray(8)
      while (pos + 8 <= fileLength) {
        r.seek(pos)
        r.readFully(chunkHead)
        val id = String(chunkHead, 0, 4, Charsets.US_ASCII)
        val size = ByteBuffer.wrap(chunkHead, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        val body = pos + 8
        if (id == "fmt ") {
          check(size >= 16 && body + 16 <= fileLength) { "WAV fmt 块损坏: ${file.absolutePath}" }
          val fmt = ByteArray(16)
          r.seek(body)
          r.readFully(fmt)
          val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
          audioFormat = bb.getShort(0).toInt()
          channels = bb.getShort(2).toInt()
          sampleRate = bb.getInt(4)
          bits = bb.getShort(14).toInt()
        } else if (id == "data") {
          offset = body
          // use the declared data length (clamped to the file), not everything after the header
          dataBytes = minOf(size, (fileLength - body).coerceAtLeast(0L))
          break
        }
        pos = body + size + (size and 1L)
      }
      check(offset >= 0 && offset <= fileLength) { "WAV 缺少 data 块: ${file.absolutePath}" }
      check(audioFormat == 1 && channels == 1 && bits == 16 && sampleRate == SAMPLE_RATE) {
        "仅支持 16 kHz 单声道 16-bit PCM WAV: ${file.absolutePath} " +
          "(sampleRate=$sampleRate format=$audioFormat channels=$channels bits=$bits)"
      }
      dataOffset = offset
      sampleCount = dataBytes / 2
      raf = r
    } catch (e: Throwable) {
      r.close()
      throw e
    }
  }

  override fun read(startSample: Long, dst: FloatArray) {
    require(startSample >= 0) { "startSample=$startSample" }
    if (dst.isEmpty()) return
    val available =
      if (startSample >= sampleCount) 0 else minOf(sampleCount - startSample, dst.size.toLong()).toInt()
    if (available == 0) {
      dst.fill(0f)
      return
    }
    raf.seek(dataOffset + startSample * 2)
    var done = 0
    while (done < available) {
      val n = minOf(available - done, CHUNK_SAMPLES)
      raf.readFully(byteBuf, 0, n * 2)
      ByteBuffer.wrap(byteBuf, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shortBuf, 0, n)
      for (i in 0 until n) dst[done + i] = shortBuf[i] / 32768f
      done += n
    }
    if (available < dst.size) dst.fill(0f, available, dst.size)
  }

  override fun close() {
    raf.close()
  }

  private companion object {
    const val CHUNK_SAMPLES = 4096
    const val SAMPLE_RATE = 16_000
  }
}
