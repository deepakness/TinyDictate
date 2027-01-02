package expo.modules.tinyasr.file

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSplitterTest {
  private fun sound(seconds: Double, level: Float = 0.1f) =
    FloatArray((seconds * 16_000).toInt()) { if (it % 2 == 0) level else -level }

  private fun split(audio: FloatArray, chunk: Int = 16_000): List<AudioSpan> {
    val splitter = SpeechSplitter()
    val spans = audio.toList().chunked(chunk).flatMap { splitter.push(it.toFloatArray()) }
    return spans + listOfNotNull(splitter.finish())
  }

  @Test
  fun cutsInTheMiddleOfAPause() {
    val spans = split(sound(3.0) + sound(0.6, 0.001f) + sound(2.0))
    assertEquals(2, spans.size)
    assertTrue(spans[0].endsInPause)
    assertEquals(3.2, spans[0].endSample / 16_000.0, 0.11)
  }

  @Test
  fun neverLosesOrRepeatsAudio() {
    val audio = FloatArray(16_000 * 40 + 777) { i -> if ((i / 16_000) % 5 == 4) 0f else ((i * 31) % 200 - 100) / 1_000f }
    for (chunk in listOf(16_000, 1_234)) {
      val spans = split(audio, chunk)
      assertArrayEquals(audio, spans.flatMap { it.pcm.toList() }.toFloatArray(), 0f)
      spans.zipWithNext { a, b -> assertEquals(a.endSample, b.startSample) }
    }
  }

  @Test
  fun cutsLongSpeechWithoutPausesWhereItIsQuietest() {
    val spans = split(sound(6.5) + sound(0.2, 0.03f) + sound(5.0))
    assertFalse(spans[0].endsInPause)
    assertEquals(6.6, spans[0].endSample / 16_000.0, 0.11)
  }

  @Test
  fun anEmptyRecordingHasNoSpans() {
    assertNull(SpeechSplitter().finish())
  }

  @Test
  fun customVadPredicateCutsEvenUnderConstantLoudBackgroundNoise() {
    // Loud constant audio where RMS never dips, but VAD flags silence between 2.0s and 2.5s.
    var frameIdx = 0
    val splitter = SpeechSplitter { _ ->
      val idx = frameIdx++
      idx !in 20..24
    }
    val audio = sound(4.5, level = 0.2f)
    val spans = splitter.push(audio) + listOfNotNull(splitter.finish())
    assertEquals(2, spans.size)
    assertTrue(spans[0].endsInPause)
    assertArrayEquals(audio, spans.flatMap { it.pcm.toList() }.toFloatArray(), 0f)
  }

  @Test
  fun splitAtQuietestPreservesAllSamplesAndCutsAtInternalDip() {
    val audio = sound(2.0, 0.1f) + sound(0.2, 0.005f) + sound(2.0, 0.1f)
    val span = AudioSpan(16_000L, audio, endsInPause = true)
    val pair = SpeechSplitter.splitAtQuietest(span)!!
    assertArrayEquals(audio, pair.first.pcm + pair.second.pcm, 0f)
    assertEquals(pair.first.endSample, pair.second.startSample)
    assertEquals(3.0, pair.first.endSample / 16_000.0, 0.25)
  }
}
