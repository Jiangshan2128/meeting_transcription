package com.nemotron3diar

/** Read-only windowed PCM source mirrored from the app's domain port. */
interface PcmWindowSource {
  /** Total samples (16 kHz: 1 second = 16000). */
  val sampleCount: Long

  /** Reads [startSample, startSample + dst.size) into [dst]; samples outside the stream are zero. */
  fun read(startSample: Long, dst: FloatArray)
}
