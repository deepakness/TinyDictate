package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceMemoryTest {
  private fun sizeOf(reportedGb: Double) = DeviceMemory.gigabytes((reportedGb * 1024 * 1024 * 1024).toLong())

  @Test
  fun roundsUpToTheSizePhonesAreSoldWith() {
    assertEquals(8, sizeOf(7.29)) // Pixel 7a
    assertEquals(8, sizeOf(8.0))
    assertEquals(12, sizeOf(11.2))
    assertEquals(6, sizeOf(5.5))
    assertEquals(4, sizeOf(3.6))
    assertEquals(3, sizeOf(2.7))
    assertEquals(64, sizeOf(64.0))
  }
}
