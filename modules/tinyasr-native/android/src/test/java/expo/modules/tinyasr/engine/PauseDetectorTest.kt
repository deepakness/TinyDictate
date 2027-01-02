package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class PauseDetectorTest {
  private val random = Random(7)

  /** 100 ms chunks. Speech alternates between syllables and the short gaps between them. */
  private fun noise(seconds: Double, level: Float) = List((seconds * 10).toInt()) { chunk(level) }

  private fun speech(seconds: Double, level: Float, room: Float) =
    List((seconds * 10).toInt()) { chunk(if (it % 4 == 3) room else level) }

  private fun chunk(level: Float) =
    FloatArray(1_600) { (random.nextFloat() * 2 - 1) * level * 1.732f }

  /** Seconds until it stops, or null. Words are only heard where [words] says so. */
  private fun stopsAt(audio: List<FloatArray>, words: (Int) -> Boolean = { false }): Double? {
    val detector = PauseDetector(5_000L)
    val index = audio.indices.firstOrNull { detector.push(audio[it], words(it)) } ?: return null
    return (index + 1) / 10.0
  }

  @Test
  fun `a pause of three seconds does not stop it, even when speaking softly`() {
    val audio = speech(3.0, 0.012f, 0.002f) + noise(3.0, 0.002f) +
      speech(3.0, 0.012f, 0.002f) + noise(3.0, 0.002f) + speech(2.0, 0.012f, 0.002f)
    assertNull(stopsAt(audio) { it < 30 })
  }

  @Test
  fun `it stops after five seconds of silence`() {
    val audio = speech(4.0, 0.08f, 0.003f) + noise(10.0, 0.003f)
    assertEquals(8.9, stopsAt(audio) { it < 40 }!!, 0.3)
  }

  @Test
  fun `silence sent while the microphone starts does not confuse it`() {
    val audio = noise(0.5, 0f) + speech(4.0, 0.08f, 0.006f) + noise(20.0, 0.006f)
    assertEquals(9.4, stopsAt(audio) { it < 45 }!!, 0.6)
  }

  @Test
  fun `it also stops in a noisy place`() {
    val audio = speech(4.0, 0.1f, 0.02f) + noise(10.0, 0.02f)
    assertEquals(8.9, stopsAt(audio) { it < 40 }!!, 0.6)
  }

  @Test
  fun `sound that never becomes words ends it eventually`() {
    val audio = speech(60.0, 0.08f, 0.003f)
    assertEquals(23.0, stopsAt(audio) { it < 20 }!!, 0.3)
  }

  @Test
  fun `continuous speech never stops it`() {
    assertNull(stopsAt(speech(120.0, 0.05f, 0.004f)) { it % 10 == 0 })
  }

  @Test
  fun `it gives up when nobody says anything, even with the microphone blocked`() {
    for (room in listOf(0f, 0.002f, 0.03f)) {
      val detector = PauseDetector(5_000L)
      val index = noise(30.0, room).indexOfFirst {
        detector.push(it, heardWords = false)
        detector.nothingSaid
      }
      assertEquals(14.9, index / 10.0, 0.01)
    }
  }

  @Test
  fun `someone who starts speaking at the last moment is not cut off`() {
    for (thinking in listOf(13.0, 14.0, 14.8)) {
      val audio = noise(thinking, 0.003f) + speech(6.0, 0.08f, 0.003f)
      val firstWord = ((thinking + 2.5) * 10).toInt()
      val detector = PauseDetector(5_000L)
      val stopped = audio.indices.any {
        detector.push(audio[it], heardWords = it >= firstWord && it % 10 == 0 || it == firstWord)
        detector.nothingSaid
      }
      assertEquals("after $thinking s", false, stopped)
    }
  }

  @Test
  fun `confident end of turn stops sooner than a mid-thought pause`() {
    val audio = speech(3.0, 0.08f, 0.003f) + noise(10.0, 0.003f)
    val detector = PauseDetector(5_000L)
    val stopIndex = audio.indices.firstOrNull { idx ->
      if (idx == 30) detector.notifyEndOfTurn(0.92)
      detector.push(audio[idx], heardWords = idx < 30)
    }!!
    // Stops around 3.0 + 2.5 = 5.5 s instead of waiting until 8.0 s.
    assertEquals(5.5, (stopIndex + 1) / 10.0, 0.4)

    // Mid-thought (low EOU) keeps waiting the full 5.0 s.
    val midThought = PauseDetector(5_000L)
    val midStop = audio.indices.firstOrNull { idx ->
      if (idx == 30) midThought.notifyEndOfTurn(0.25)
      midThought.push(audio[idx], heardWords = idx < 30)
    }!!
    assertEquals(8.0, (midStop + 1) / 10.0, 0.4)
  }
}
