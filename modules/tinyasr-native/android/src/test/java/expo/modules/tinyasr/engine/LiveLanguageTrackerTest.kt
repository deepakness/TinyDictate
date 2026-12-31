package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LiveLanguageTrackerTest {
  private val en = LanguageChoice("en-ru-uk.tzf", "en", "English")
  private val hi = LanguageChoice("hi-mr-ur.tzf", "hi", "Hindi")
  private val es = LanguageChoice("es-pt.tzf", "es", "Spanish")

  private var heard = AutoDetectPolicy.LidPrediction("en", 0.95f)
  private var checks = 0
  private val tracker = LiveLanguageTracker(
    candidates = listOf(en, hi, es),
    detect = { checks++; heard },
    speechSamples = { pcm -> pcm.count { it != 0f } }
  )

  private fun speak(chunks: Int, current: LanguageChoice, level: Float = 0.1f): LiveLanguageTracker.Switch? {
    repeat(chunks) { tracker.push(FloatArray(1600) { level }, current)?.let { return it } }
    return null
  }

  private fun pause(chunks: Int, current: LanguageChoice) = speak(chunks, current, level = 0f)

  @Test
  fun switchesInTheMiddleOfASentenceAndRewindsToTheQuietestMoment() {
    assertNull(speak(20, en))
    assertNull(speak(1, en, level = 0.02f)) // a dip between two words, at 2.0 s
    assertNull(speak(8, en)) // detection needs about a second of the new language to notice
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    val switch = speak(20, en)
    assertNotNull(switch)
    assertEquals(hi, switch!!.choice)
    val startChunk = (switch.startSample / 1600).toInt()
    assertEquals(true, startChunk in 19..20)
  }

  @Test
  fun oneSurprisingResultIsNotEnough() {
    speak(20, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.99f)
    assertNull(speak(LiveLanguageTracker.CHECK_STEP_CHUNKS, en))
    heard = AutoDetectPolicy.LidPrediction("en", 0.9f)
    assertNull(speak(30, en))
  }

  @Test
  fun unsureResultsNeverSwitch() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.79f)
    assertNull(speak(60, en))
  }

  @Test
  fun hindiKeepsWritingEnglishButStillLeavesForOtherLanguages() {
    heard = AutoDetectPolicy.LidPrediction("en", 0.99f)
    assertNull(speak(60, hi))
    heard = AutoDetectPolicy.LidPrediction("es", 0.95f)
    assertEquals(es, speak(30, hi)?.choice)
  }

  @Test
  fun aShortPhraseAfterAPauseSwitchesOnceItEnds() {
    speak(20, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    assertNull(speak(8, en))
    val switch = pause(5, en)
    assertEquals(hi, switch?.choice)
    assertEquals(true, switch!!.startSample >= 20 * 1600L)
  }

  @Test
  fun stoppingRightAfterAShortPhraseStillSwitches() {
    speak(20, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    assertNull(speak(8, en))
    assertEquals(hi, tracker.finish(en)?.choice)
  }

  @Test
  fun silenceIsNeverChecked() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.99f)
    assertNull(pause(100, en))
    assertNull(tracker.finish(en))
    assertEquals(0, checks)
  }

  @Test
  fun audioBeforeASwitchDoesNotCauseAnotherOne() {
    speak(20, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.95f)
    val switch = speak(20, en)!!
    heard = AutoDetectPolicy.LidPrediction("es", 0.95f)
    val again = speak(30, hi)!!
    assertEquals(true, again.startSample >= switch.startSample)
  }
}
