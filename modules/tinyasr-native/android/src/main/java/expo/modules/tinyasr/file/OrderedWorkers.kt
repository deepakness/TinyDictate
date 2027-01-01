package expo.modules.tinyasr.file

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs work on a few threads and hands the results back in the order the work was added.
 *
 * Belongs to one thread, which also gets any error. [onWait] is called about every 100 ms while that
 * thread has to wait, so progress keeps moving.
 */
internal class OrderedWorkers<T>(
  workers: Int,
  onThreadStart: () -> Unit,
  private val onResult: (T) -> Unit,
  private val onWait: () -> Unit
) {
  /** Two more than can run, so nobody waits for work, without keeping hours of audio in memory. */
  private val maxPending = workers + 2
  private val pending = ArrayDeque<Future<T>>()
  private val pool = Executors.newFixedThreadPool(workers) { work ->
    Thread({
      onThreadStart()
      work.run()
    }, "TinyAsrFile")
  }

  fun add(work: () -> T) {
    deliverFinished()
    while (pending.size >= maxPending) deliverNext()
    pending.addLast(pool.submit(work))
  }

  fun deliverFinished() {
    while (pending.firstOrNull()?.isDone == true) deliverNext()
  }

  /** Returns once no work is left. */
  fun finish() {
    while (pending.isNotEmpty()) deliverNext()
  }

  private fun deliverNext() {
    val next = pending.first()
    while (true) {
      try {
        val result = next.get(WAIT_MS, TimeUnit.MILLISECONDS)
        pending.removeFirst()
        onResult(result)
        return
      } catch (_: TimeoutException) {
        onWait()
      } catch (e: ExecutionException) {
        throw e.cause ?: e
      }
    }
  }

  /** Drops waiting work and returns when running work has stopped: the models may be freed after this. */
  fun close() {
    pending.forEach { it.cancel(false) }
    pending.clear()
    pool.shutdown()
    while (!pool.awaitTermination(1, TimeUnit.SECONDS)) Unit
  }

  private companion object {
    const val WAIT_MS = 100L
  }
}
