package expo.modules.tinyasr.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatRingBufferTest {
  @Test
  fun pushPollAndWrapAroundPreserveExactSamples() {
    val ring = FloatRingBuffer(initialCapacity = 64)
    val a = FloatArray(50) { it.toFloat() }
    val b = FloatArray(40) { (it + 50).toFloat() }
    ring.push(a)
    assertEquals(50, ring.size)

    val out1 = FloatArray(30)
    assertEquals(30, ring.pollInto(out1))
    assertArrayEquals(FloatArray(30) { it.toFloat() }, out1, 0f)
    assertEquals(20, ring.size)

    // Pushing 40 into capacity 64 with head=30 wraps around without growing
    ring.push(b)
    assertEquals(60, ring.size)
    val out2 = FloatArray(60)
    assertEquals(60, ring.pollInto(out2))
    assertArrayEquals(FloatArray(60) { (it + 30).toFloat() }, out2, 0f)
    assertTrue(ring.isEmpty())
  }

  @Test
  fun growsAutomaticallyAndTrimsToLastSamples() {
    val ring = FloatRingBuffer(initialCapacity = 64)
    val big = FloatArray(200) { it.toFloat() }
    ring.push(big)
    assertEquals(200, ring.size)
    assertArrayEquals(big, ring.toFloatArray(), 0f)

    ring.trimToLast(50)
    assertEquals(50, ring.size)
    assertArrayEquals(FloatArray(50) { (it + 150).toFloat() }, ring.toFloatArray(), 0f)
  }
}
