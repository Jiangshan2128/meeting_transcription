package com.example.meetingrecording.domain.port

/**
 * 只读 PCM 窗口源：16 kHz mono float PCM，按需读取窗口，不要求整段驻留内存。
 * 离线 ASR / Diar / 声纹各自按自己的窗口读取。
 */
interface PcmWindowSource {
  /** 总采样数（16 kHz 下 1 秒 = 16000）。 */
  val sampleCount: Long

  /** 读 [startSample, startSample + dst.size) 到 [dst]；越界部分补 0。 */
  fun read(startSample: Long, dst: FloatArray)
}
