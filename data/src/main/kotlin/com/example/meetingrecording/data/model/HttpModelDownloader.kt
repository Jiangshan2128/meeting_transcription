package com.example.meetingrecording.data.model

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** HTTPS 下载到 filesDir；按期望大小校验（LiteRT Get-a-model 约定）。 */
object HttpModelDownloader {
  private const val TAG = "AdaTest"
  private const val CONNECT_TIMEOUT_MS = 30_000
  private const val READ_TIMEOUT_MS = 120_000

  suspend fun download(
    urls: List<String>,
    dest: File,
    expectedBytes: Long,
    onProgress: (Float, String) -> Unit,
  ) = withContext(Dispatchers.IO) {
    require(urls.isNotEmpty()) { "无下载 URL" }
    dest.parentFile?.mkdirs()
    if (dest.isFile && sizeOk(dest.length(), expectedBytes)) {
      onProgress(1f, "已缓存 ${dest.name}")
      return@withContext
    }
    var lastError: Throwable? = null
    for ((index, url) in urls.withIndex()) {
      coroutineContext.ensureActive()
      val tmp = File(dest.absolutePath + ".part")
      runCatching { if (tmp.exists()) tmp.delete() }
      try {
        onProgress(0f, "下载 ${dest.name}（源 ${index + 1}/${urls.size}）…")
        downloadOne(url, tmp, expectedBytes, onProgress)
        if (expectedBytes > 0 && !sizeOk(tmp.length(), expectedBytes)) {
          error("大小不符: ${tmp.length()} vs expect $expectedBytes ($url)")
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
          tmp.copyTo(dest, overwrite = true)
          tmp.delete()
        }
        check(dest.isFile && dest.length() > 0) { "无法写入 ${dest.absolutePath}" }
        Log.i(TAG, "下载完成 ${dest.name} bytes=${dest.length()} from=$url")
        onProgress(1f, "已下载 ${dest.name}")
        return@withContext
      } catch (t: Throwable) {
        lastError = t
        Log.w(TAG, "下载失败 $url: ${t.message}")
        runCatching { tmp.delete() }
      }
    }
    throw lastError ?: IllegalStateException("全部镜像下载失败: ${dest.name}")
  }

  private fun downloadOne(
    url: String,
    tmp: File,
    expectedBytes: Long,
    onProgress: (Float, String) -> Unit,
  ) {
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
      instanceFollowRedirects = true
      connectTimeout = CONNECT_TIMEOUT_MS
      readTimeout = READ_TIMEOUT_MS
      requestMethod = "GET"
      setRequestProperty("User-Agent", "MeetingRecording/1.0")
      // HF 大文件偶发需要
      setRequestProperty("Accept", "*/*")
    }
    try {
      val code = conn.responseCode
      if (code !in 200..299) error("HTTP $code for $url")
      val total = when {
        expectedBytes > 0 -> expectedBytes
        conn.contentLengthLong > 0 -> conn.contentLengthLong
        else -> -1L
      }
      conn.inputStream.use { input ->
        FileOutputStream(tmp).use { output ->
          val buf = ByteArray(256 * 1024)
          var written = 0L
          var lastUi = 0L
          while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            output.write(buf, 0, n)
            written += n
            val step = if (total > 0) maxOf(total / 50, 512_000L) else 2_000_000L
            if (written - lastUi >= step) {
              lastUi = written
              val frac = if (total > 0) {
                (written.toDouble() / total).toFloat().coerceIn(0f, 0.99f)
              } else {
                0.5f
              }
              onProgress(frac, "下载 ${tmp.nameWithoutExtension} ${"%.0f".format(frac * 100)}%")
            }
          }
          output.flush()
        }
      }
    } finally {
      conn.disconnect()
    }
  }

  fun sizeOk(actual: Long, expected: Long): Boolean {
    if (expected <= 0) return actual > 0
    if (actual == expected) return true
    val tol = maxOf(1024L, (expected * 0.005).toLong())
    return kotlin.math.abs(actual - expected) <= tol
  }
}
