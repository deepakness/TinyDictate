package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoDetectPolicyTest {
  private val en = LanguageChoice("en-ru-uk.tzf", "en", "English")
  private val hi = LanguageChoice("hi-mr-ur.tzf", "hi", "Hindi")
  private val fr = LanguageChoice("fr-de.tzf", "fr", "French")
  private val candidates = listOf(en, hi, fr)

  @Test
  fun parseRawResultExtractsCodeAndClampsProbability() {
    val parsed = AutoDetectPolicy.parseRawResult("hi:0.8732")
    assertEquals("hi", parsed?.code)
    assertEquals(0.8732f, parsed?.probability ?: 0f, 0.0001f)
    assertNull(AutoDetectPolicy.parseRawResult(null))
    assertNull(AutoDetectPolicy.parseRawResult("   "))
  }

  @Test
  fun decideInitialAcceptsHighConfidenceSwitchImmediately() {
    val decision = AutoDetectPolicy.decideInitial(
      prediction = AutoDetectPolicy.LidPrediction("hi", 0.84f),
      candidates = candidates,
      lastDetectedCode = "en",
      activePackFile = "en-ru-uk.tzf",
      force = false
    )
    assertTrue(decision is AutoDetectPolicy.Decision.Pick)
    val pick = decision as AutoDetectPolicy.Decision.Pick
    assertEquals("hi", pick.choice.code)
    assertTrue(pick.confident)
  }

  @Test
  fun decideInitialWaitsOnUncertainSwitchThenFallsBackToPriorWhenForced() {
    val waiting = AutoDetectPolicy.decideInitial(
      prediction = AutoDetectPolicy.LidPrediction("fr", 0.52f),
      candidates = candidates,
      lastDetectedCode = "hi",
      activePackFile = "en-ru-uk.tzf",
      force = false
    )
    assertTrue(waiting is AutoDetectPolicy.Decision.WaitForMoreSpeech)

    val forced = AutoDetectPolicy.decideInitial(
      prediction = AutoDetectPolicy.LidPrediction("fr", 0.52f),
      candidates = candidates,
      lastDetectedCode = "hi",
      activePackFile = "en-ru-uk.tzf",
      force = true
    )
    assertTrue(forced is AutoDetectPolicy.Decision.Pick)
    val pick = forced as AutoDetectPolicy.Decision.Pick
    assertEquals("hi", pick.choice.code)
    assertFalse(pick.confident)
  }

  @Test
  fun decideInitialConfirmsPriorLanguageAtModerateConfidence() {
    val decision = AutoDetectPolicy.decideInitial(
      prediction = AutoDetectPolicy.LidPrediction("en", 0.58f),
      candidates = candidates,
      lastDetectedCode = "en",
      activePackFile = "en-ru-uk.tzf",
      force = false
    )
    assertTrue(decision is AutoDetectPolicy.Decision.Pick)
    assertEquals("en", (decision as AutoDetectPolicy.Decision.Pick).choice.code)
  }

  @Test
  fun decideMidDictationSwitchEnforcesHysteresisAndMinSpeech() {
    // Too short -> do not switch
    assertNull(
      AutoDetectPolicy.decideMidDictationSwitch(
        prediction = AutoDetectPolicy.LidPrediction("hi", 0.95f),
        currentLanguage = en,
        candidates = candidates,
        speechSamplesInSegment = 16_000
      )
    )
    // Confidence below 0.80 -> do not switch
    assertNull(
      AutoDetectPolicy.decideMidDictationSwitch(
        prediction = AutoDetectPolicy.LidPrediction("hi", 0.74f),
        currentLanguage = en,
        candidates = candidates,
        speechSamplesInSegment = 24_000
      )
    )
    // Same language -> do not switch
    assertNull(
      AutoDetectPolicy.decideMidDictationSwitch(
        prediction = AutoDetectPolicy.LidPrediction("en", 0.96f),
        currentLanguage = en,
        candidates = candidates,
        speechSamplesInSegment = 24_000
      )
    )
    // Strong evidence on a new language -> switch!
    val switched = AutoDetectPolicy.decideMidDictationSwitch(
      prediction = AutoDetectPolicy.LidPrediction("hi", 0.88f),
      currentLanguage = en,
      candidates = candidates,
      speechSamplesInSegment = 25_000
    )
    assertEquals("hi", switched?.code)
  }

  @Test
  fun decideFileSegmentSmoothsShortUncertainTurns() {
    val stay = AutoDetectPolicy.decideFileSegment(
      prediction = AutoDetectPolicy.LidPrediction("fr", 0.60f),
      previous = en,
      candidates = candidates,
      speechSamples = 20_000,
      activePackFile = en.packFile
    )
    assertEquals("en", stay.code)

    val switch = AutoDetectPolicy.decideFileSegment(
      prediction = AutoDetectPolicy.LidPrediction("hi", 0.82f),
      previous = en,
      candidates = candidates,
      speechSamples = 22_000,
      activePackFile = en.packFile
    )
    assertEquals("hi", switch.code)
  }
}
