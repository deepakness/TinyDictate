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

  @Test
  fun parseAnalysisAndMarginAwareInitialDecision() {
    val parsed = AutoDetectPolicy.parseAnalysis("18400|hi:0.6000,en:0.0400,other:0.3600")!!
    assertEquals(18400, parsed.speechSamples)
    assertEquals(0.60f, parsed.probabilityFor(hi), 0.001f)
    assertEquals(0.04f, parsed.probabilityFor(en), 0.001f)

    // Clear 15x top-1/top-2 margin confirms immediately even below 0.70.
    val clearMargin = AutoDetectPolicy.decideInitialFromAnalysis(
      analysis = parsed,
      candidates = candidates,
      lastDetectedCode = "en",
      activePackFile = en.packFile,
      force = false
    )
    assertTrue(clearMargin is AutoDetectPolicy.Decision.Pick)
    assertEquals("hi", (clearMargin as AutoDetectPolicy.Decision.Pick).choice.code)

    // Close top-2 competition waits for more speech even near 0.65.
    val closeRace = AutoDetectPolicy.parseAnalysis("18400|hi:0.6500,en:0.3400")!!
    val waiting = AutoDetectPolicy.decideInitialFromAnalysis(
      analysis = closeRace,
      candidates = candidates,
      lastDetectedCode = "en",
      activePackFile = en.packFile,
      force = false
    )
    assertTrue(waiting is AutoDetectPolicy.Decision.WaitForMoreSpeech)
  }

  @Test
  fun sameAcousticScriptVariantsDoNotDiluteTopTwoMargin() {
    val uzLatn = LanguageChoice("uz.tzf", "uz-Latn", "Uzbek (Latin)")
    val uzCyrl = LanguageChoice("uz.tzf", "uz-Cyrl", "Uzbek (Cyrillic)")
    val analysis = AutoDetectPolicy.parseAnalysis("18400|uz:0.6200,en:0.0300")!!
    val decision = AutoDetectPolicy.decideInitialFromAnalysis(
      analysis = analysis,
      candidates = listOf(uzLatn, uzCyrl, en),
      lastDetectedCode = "en",
      activePackFile = en.packFile,
      force = false,
      contextText = "Салом дўстлар"
    )
    assertTrue(decision is AutoDetectPolicy.Decision.Pick)
    val pick = decision as AutoDetectPolicy.Decision.Pick
    assertEquals("uz-Cyrl", pick.choice.code)
    assertTrue(pick.confident)
  }
}
