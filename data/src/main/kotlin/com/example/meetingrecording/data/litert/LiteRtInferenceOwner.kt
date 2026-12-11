package com.example.meetingrecording.data.litert

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * LiteRT 官方约束：CompiledModel 的 create/run/close 必须在同一串行后台线程。
 */
class LiteRtInferenceOwner(
  threadName: String = "litert-owner",
) : AutoCloseable {
  private val executor = Executors.newSingleThreadExecutor { r ->
    Thread(r, threadName).apply { isDaemon = true }
  }
  val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
  private val closed = AtomicBoolean(false)

  suspend fun <T> runOnOwner(block: () -> T): T = withContext(dispatcher) {
    check(!closed.get()) { "LiteRtInferenceOwner 已关闭" }
    block()
  }

  /** 非挂起投递（录音扇出路径用）。 */
  fun executeAsync(block: () -> Unit) {
    if (closed.get()) return
    try {
      executor.execute {
        if (closed.get()) return@execute
        try {
          block()
        } catch (t: Throwable) {
          Log.e(TAG, "owner task failed", t)
        }
      }
    } catch (_: RejectedExecutionException) {
    }
  }

  suspend fun <T> runBlockingOnOwner(block: () -> T): T = suspendCoroutine { cont ->
    if (closed.get()) {
      cont.resumeWithException(IllegalStateException("LiteRtInferenceOwner 已关闭"))
      return@suspendCoroutine
    }
    try {
      executor.execute {
        try {
          cont.resume(block())
        } catch (t: Throwable) {
          cont.resumeWithException(t)
        }
      }
    } catch (t: Throwable) {
      cont.resumeWithException(t)
    }
  }

  /** 在 owner 线程执行清理后再关闭线程池。 */
  fun closeWithCleanup(cleanup: () -> Unit) {
    if (!closed.compareAndSet(false, true)) return
    val done = java.util.concurrent.CountDownLatch(1)
    try {
      executor.execute {
        try {
          cleanup()
        } catch (t: Throwable) {
          Log.e(TAG, "cleanup failed", t)
        } finally {
          done.countDown()
        }
      }
      done.await(10, java.util.concurrent.TimeUnit.SECONDS)
    } catch (t: Throwable) {
      Log.e(TAG, "closeWithCleanup schedule failed", t)
      done.countDown()
    } finally {
      executor.shutdownNow()
    }
  }

  override fun close() {
    closeWithCleanup {}
  }

  companion object {
    private const val TAG = "LiteRtInferenceOwner"
  }
}
