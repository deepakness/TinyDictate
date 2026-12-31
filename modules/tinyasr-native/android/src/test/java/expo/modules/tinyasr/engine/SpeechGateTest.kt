package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechGateTest {
  private var checks = 0
  private val chunks = ArrayList<FloatArray>()
  private val gate = SpeechGate { pcm -> checks++; pcm.count { it > 0.005f } }

  private fun hear(level: Float, count: Int, gate: SpeechGate = this.gate): Boolean {
    repeat(count) {
      chunks.add(FloatArray(1600) { level })
      if (gate.hasStarted(chunks, level)) return true
    }
    return false
  }

  @Test
  fun softSpeechStartsWithinHalfASecond() {
    assertFalse(hear(0.0003f, 50))
    assertTrue(hear(0.01f, 5))
  }

  @Test
  fun aQuietRoomNeverRunsTheDetector() {
    assertFalse(hear(0.0005f, 100))
    assertEquals(0, checks)
  }

  @Test
  fun noiseWithoutSpeechDoesNotStart() = assertFalse(hear(0.004f, 50))

  @Test
  fun loudnessDecidesWithoutADetector() {
    val plain = SpeechGate { -1 }
    assertFalse(hear(0.01f, 10, plain))
    assertTrue(hear(0.05f, 2, plain))
  }

  @Test
  fun pausesAreJudgedAgainstTheSpeakersOwnLevel() {
    assertTrue(gate.isLoud(0.012f))
    assertTrue(gate.isLoud(0.004f))
    assertFalse(gate.isLoud(0.001f))
    assertTrue(gate.isLoud(0.2f))
    assertFalse(gate.isLoud(0.012f))
  }
}
