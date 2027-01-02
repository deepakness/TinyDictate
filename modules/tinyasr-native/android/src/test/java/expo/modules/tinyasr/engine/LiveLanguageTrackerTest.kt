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
  private var ofCurrent = 0.01f
  private var checks = 0
  private val tracker = LiveLanguageTracker(
    candidates = listOf(en, hi, es),
    detect = { _, languages ->
      checks++
      if (languages.size == 1) AutoDetectPolicy.LidPrediction(languages[0].code, ofCurrent) else heard
    },
    speechSamples = { pcm -> pcm.count { it != 0f } }
  )

  private var words = 0

  private fun speak(chunks: Int, current: LanguageChoice, level: Float = 0.1f): LiveLanguageTracker.Switch? {
    repeat(chunks) { tracker.push(FloatArray(1600) { level }, current, ++words)?.let { return it } }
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

  private fun speakUnwritten(chunks: Int, current: LanguageChoice): LiveLanguageTracker.Switch? {
    repeat(chunks) { tracker.push(FloatArray(1600) { 0.1f }, current, words)?.let { return it } }
    return null
  }

  @Test
  fun englishThatTheHindiModelDoesNotWriteIsRedoneFromItsStart() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    speak(20, hi)
    pause(10, hi)
    heard = AutoDetectPolicy.LidPrediction("en", 0.7f)
    val switch = speakUnwritten(20, hi)
    assertEquals(en, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 27..32)
  }

  @Test
  fun hindiStaysWhenTheLanguageIsNotEnglish() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    assertNull(speakUnwritten(60, hi))
  }

  @Test
  fun anUnsureResultCountsOnlyAfterLongSpeechWithoutWords() {
    speak(20, hi)
    heard = AutoDetectPolicy.LidPrediction("en", 0.3f)
    assertNull(speakUnwritten(18, hi))
    assertEquals(en, speakUnwritten(8, hi)?.choice)
  }

  @Test
  fun aSentenceThatAnyModelDoesNotWriteIsRedoneInItsOwnLanguage() {
    speak(20, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("es", 0.7f)
    val switch = speakUnwritten(20, en)
    assertEquals(es, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 20..32)
  }

  @Test
  fun aLowScoreIsEnoughWhenTheCurrentLanguageIsFarLessLikely() {
    speak(20, en)
    heard = AutoDetectPolicy.LidPrediction("es", 0.18f)
    ofCurrent = 0.1f
    assertNull(speakUnwritten(30, en))
    ofCurrent = 0.01f
    assertEquals(es, speakUnwritten(6, en)?.choice)
  }

  @Test
  fun aFarLikelierLanguageWinsAfterSeveralChecksEvenWhenNonsenseIsWritten() {
    speak(20, en)
    speak(1, en, level = 0.02f)
    speak(8, en) // detection needs about a second of the new language to notice
    heard = AutoDetectPolicy.LidPrediction("es", 0.3f)
    val before = checks
    val switch = speak(30, en)
    assertEquals(es, switch?.choice)
    assertEquals(true, checks - before >= LiveLanguageTracker.FAR_LIKELIER_VOTES)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 19..20)
  }

  @Test
  fun aLowScoreNeverReplacesWordsWithoutRepeatedEvidence() {
    heard = AutoDetectPolicy.LidPrediction("es", 0.5f)
    ofCurrent = 0.2f // likelier, but not by far
    assertNull(speak(60, en))
  }

  @Test
  fun hindiNeedsAHighScoreBecauseMixedSpeechSoundsLikeIt() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.6f)
    ofCurrent = 0.001f
    assertNull(speak(60, en))
  }

  @Test
  fun aHindiSentenceWrittenAsEnglishIsRedoneWhenItEnds() {
    speak(20, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.5777f) // measured on a phone
    ofCurrent = 0.0048f
    assertNull(speak(40, en))
    val switch = pause(5, en)
    assertEquals(hi, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 27..31) // all four seconds of it
  }

  @Test
  fun englishWithIndianNamesStaysEnglishWhenItEnds() {
    // (Hindi, English) for whole sentences full of names, measured on a phone
    for ((hindi, english) in listOf(0.6097f to 0.0312f, 0.5013f to 0.2633f, 0.49f to 0.001f)) {
      heard = AutoDetectPolicy.LidPrediction("hi", hindi)
      ofCurrent = english
      assertNull(speak(25, en))
      assertNull(pause(10, en))
    }
  }

  @Test
  fun anEnglishSentenceAfterHindiIsRedoneWhenItEnds() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    speak(20, hi)
    pause(10, hi)
    heard = AutoDetectPolicy.LidPrediction("en", 0.8781f) // measured on a phone
    ofCurrent = 0.0129f
    assertNull(speak(40, hi)) // it is being written, in Hindi letters
    val switch = pause(5, hi)
    assertEquals(en, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 27..31)
  }

  @Test
  fun hindiWithEnglishWordsStaysHindiWhenItEnds() {
    for ((english, hindi) in listOf(0.18f to 0.11f, 0.45f to 0.1f, 0.35f to 0.01f)) {
      heard = AutoDetectPolicy.LidPrediction("en", english)
      ofCurrent = hindi
      assertNull(speak(25, hi))
      assertNull(pause(10, hi))
    }
  }

  @Test
  fun aSureHindiSentenceIsRedoneFromItsStartToo() {
    var probs = mapOf("en" to 0.9f, "hi" to 0.01f)
    val live = LiveLanguageTracker.withAnalyzer(listOf(en, hi, es)) { pcm, _, _ ->
      AutoDetectPolicy.LidAnalysis(pcm.count { it != 0f }, probs)
    }
    var w = 0
    fun say(chunks: Int, level: Float): LiveLanguageTracker.Switch? {
      repeat(chunks) { live.push(FloatArray(1600) { level }, en, ++w)?.let { return it } }
      return null
    }
    say(20, 0.1f)
    say(10, 0f)
    probs = mapOf("hi" to 0.35f, "en" to 0.03f)
    assertNull(say(40, 0.1f))
    probs = mapOf("hi" to 0.9196f, "en" to 0.0019f) // measured on a phone, where only 1.6 s was redone
    val switch = say(5, 0f)
    assertEquals(hi, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 27..31)
  }

  @Test
  fun englishBeforeHindiInTheSameSentenceIsNotRedone() {
    speak(20, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("en", 0.9f)
    speak(30, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.6f)
    ofCurrent = 0.003f
    assertNull(speak(20, en))
    val switch = pause(5, en)
    assertEquals(hi, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() >= 40)
  }

  @Test
  fun theEndOfASentenceThatIsStillBeingWrittenStaysInItsLanguage() {
    speak(20, en)
    speakUnwritten(6, en) // the model is a little behind
    repeat(4) { tracker.push(FloatArray(1600), en, words) }
    heard = AutoDetectPolicy.LidPrediction("es", 0.9f)
    val switch = speakUnwritten(20, en)
    assertEquals(es, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 26..30)
  }

  @Test
  fun wordsThatAreTakenBackDoNotCountAsWritten() {
    speak(20, hi)
    heard = AutoDetectPolicy.LidPrediction("en", 0.7f)
    assertNull(speakUnwritten(8, hi))
    words += 5 // it shows the English for a moment
    assertNull(speakUnwritten(2, hi))
    words -= 5
    val switch = speakUnwritten(6, hi)
    assertEquals(en, switch?.choice)
    assertEquals(true, (switch!!.startSample / 1600).toInt() in 13..26) // and the Hindi before it stays
  }

  @Test
  fun afterBorrowedEnglishOneLikelyHindiSentenceIsEnoughToReturn() {
    heard = AutoDetectPolicy.LidPrediction("hi", 0.9f)
    speak(20, hi)
    pause(10, hi)
    heard = AutoDetectPolicy.LidPrediction("en", 0.7f)
    assertEquals(en, speakUnwritten(20, hi)?.choice)
    speak(10, en)
    pause(10, en)
    heard = AutoDetectPolicy.LidPrediction("hi", 0.65f)
    assertNull(speak(15, en))
    assertEquals(hi, pause(6, en)?.choice)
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

  @Test
  fun singlePassCusumDetectsSustainedSwitchInOneAnalyzerCallPerCheck() {
    var calls = 0
    var currentProbs = mapOf("en" to 0.90f, "es" to 0.05f, "hi" to 0.05f)
    val singlePass = LiveLanguageTracker.withAnalyzer(
      candidates = listOf(en, hi, es),
      analyze = { pcm, _, _ ->
        calls++
        AutoDetectPolicy.LidAnalysis(pcm.count { it != 0f }, currentProbs)
      }
    )

    var w = 0
    repeat(16) { singlePass.push(FloatArray(1600) { 0.1f }, en, ++w) }
    val callsBefore = calls
    currentProbs = mapOf("es" to 0.45f, "en" to 0.02f, "hi" to 0.02f)

    var switched: LiveLanguageTracker.Switch? = null
    repeat(20) {
      if (switched == null) {
        switched = singlePass.push(FloatArray(1600) { 0.1f }, en, ++w)
      }
    }
    assertNotNull(switched)
    assertEquals(es, switched!!.choice)
    // CUSUM with 0.45 vs 0.02 triggers in just 3 single-pass calls (instead of 2x neural calls per check).
    assertEquals(true, (calls - callsBefore) <= 4)
  }

  @Test
  fun staleAsyncCheckIsIgnoredAfterExternalSwitch() {
    val asyncTracker = LiveLanguageTracker.withAnalyzer(
      candidates = listOf(en, hi, es),
      analyze = { _, _, _ -> null }
    )
    var req: LiveLanguageTracker.CheckRequest? = null
    repeat(16) {
      val r = asyncTracker.pushAndPrepareCheck(FloatArray(1600) { 0.1f }, en, it + 1)
      if (r != null) req = r
    }
    assertNotNull(req)
    asyncTracker.markExternalSwitch()
    val staleResult = AutoDetectPolicy.LidAnalysis(16_000, mapOf("es" to 0.99f, "en" to 0.01f))
    assertNull(asyncTracker.applyAnalysis(req!!, staleResult, en))
  }

  @Test
  fun samePackAcousticVariantsNeverOscillate() {
    val uzLatn = LanguageChoice("uz.tzf", "uz-Latn", "Uzbek (Latin)")
    val uzCyrl = LanguageChoice("uz.tzf", "uz-Cyrl", "Uzbek (Cyrillic)")
    val variantTracker = LiveLanguageTracker.withAnalyzer(
      candidates = listOf(uzLatn, uzCyrl, en),
      analyze = { pcm, _, _ -> AutoDetectPolicy.LidAnalysis(pcm.count { it != 0f }, mapOf("uz" to 0.98f, "en" to 0.02f)) }
    )
    var w = 0
    repeat(40) {
      assertNull(variantTracker.push(FloatArray(1600) { 0.1f }, uzCyrl, ++w))
    }
  }
}
