package expo.modules.tinyasr.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OrderedWorkersTest {
  private val results = ArrayList<Int>()
  private var waits = 0
  private val started = AtomicInteger()
  private val workers = OrderedWorkers<Int>(
    workers = 4,
    onThreadStart = { started.incrementAndGet() },
    onResult = { results.add(it) },
    onWait = { waits++ }
  )

  @Test
  fun resultsKeepTheirOrderAndWorkRunsAtTheSameTime() {
    val running = AtomicInteger()
    val most = AtomicInteger()
    repeat(20) { i ->
      workers.add {
        most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
        Thread.sleep(if (i % 4 == 0) 60 else 5)
        running.decrementAndGet()
        i
      }
    }
    workers.finish()
    workers.close()
    assertEquals((0 until 20).toList(), results)
    assertTrue(most.get() in 2..4)
    assertEquals(4, started.get())
  }

  @Test
  fun reportsWaitingAndErrors() {
    workers.add { Thread.sleep(350); 1 }
    workers.add { throw IllegalStateException("broken") }
    assertThrows(IllegalStateException::class.java) { workers.finish() }
    assertEquals(listOf(1), results)
    assertTrue(waits >= 2)
    workers.close()
  }

  @Test
  fun closingWaitsForRunningWorkAndDropsTheRest() {
    val done = AtomicInteger()
    repeat(6) { workers.add { Thread.sleep(50); done.incrementAndGet() } }
    Thread.sleep(20)
    workers.close()
    val finished = done.get()
    Thread.sleep(120)
    assertEquals(finished, done.get())
    assertTrue(finished <= 4)
  }
}
