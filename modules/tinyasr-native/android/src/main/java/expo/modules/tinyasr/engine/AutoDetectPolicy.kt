package expo.modules.tinyasr.engine

/**
 * Pure decision logic for spoken language auto-detection (TinyLID).
 *
 * Separates initial utterance detection, between-sentence mid-dictation language switching,
 * and audio-file segment detection so every threshold and fallback path is deterministic and
 * unit-tested without native dependencies.
 */
object AutoDetectPolicy {
  const val SAMPLE_RATE = 16_000

  /** Initial detection waits for ~1.5s of VAD-confirmed speech (or a short pause after 0.6s). */
  const val INITIAL_TARGET_SPEECH_SAMPLES = 24_000
  const val INITIAL_MIN_SPEECH_SAMPLES_ON_PAUSE = 9_600
  const val INITIAL_RETRY_STEP_SAMPLES = 12_800
  const val INITIAL_CONFIDENCE_THRESHOLD = 0.70f

  /** Mid-dictation between-sentence switching requires stronger evidence (hysteresis) so it never flaps. */
  const val MID_SWITCH_MIN_SPEECH_SAMPLES = 24_000
  const val MID_SWITCH_CONFIDENCE_THRESHOLD = 0.80f

  /** Uploaded file segment detection (can use longer windows, slightly lower threshold). */
  const val FILE_MIN_SPEECH_SAMPLES = 19_200
  const val FILE_SWITCH_CONFIDENCE_THRESHOLD = 0.68f

  data class LidPrediction(val code: String, val probability: Float)

  sealed class Decision {
    data object WaitForMoreSpeech : Decision()
    data class Pick(val choice: LanguageChoice, val confident: Boolean, val probability: Float) : Decision()
  }

  fun parseRawResult(raw: String?): LidPrediction? {
    if (raw.isNullOrBlank()) return null
    val code = raw.substringBefore(':').trim()
    if (code.isEmpty()) return null
    val prob = raw.substringAfter(':', "0").toFloatOrNull() ?: 0f
    return LidPrediction(code, prob.coerceIn(0f, 1f))
  }

  fun matchCandidate(code: String?, candidates: List<LanguageChoice>): LanguageChoice? {
    if (code.isNullOrBlank()) return null
    val exact = candidates.firstOrNull { it.code.equals(code, ignoreCase = true) }
    if (exact != null) return exact
    val base = code.substringBefore('-').substringBefore('_')
    return candidates.firstOrNull {
      it.code.equals(base, ignoreCase = true) ||
        it.code.startsWith("$base-", ignoreCase = true) ||
        it.code.startsWith("${base}_", ignoreCase = true)
    }
  }

  /**
   * Resolves the user's preferred fallback language when auto-detect is uncertain:
   * 1. Last confidently detected language (if still among installed candidates)
   * 2. Active pack's primary candidate
   * 3. First preferred language candidate
   */
  fun fallbackCandidate(
    candidates: List<LanguageChoice>,
    lastDetectedCode: String?,
    activePackFile: String?
  ): LanguageChoice {
    require(candidates.isNotEmpty()) { "candidates must not be empty" }
    matchCandidate(lastDetectedCode, candidates)?.let { return it }
    if (!activePackFile.isNullOrBlank()) {
      candidates.firstOrNull { it.packFile == activePackFile }?.let { return it }
    }
    return candidates.first()
  }

  /**
   * Decides whether to lock in an initial language or wait for more speech.
   *
   * When `force` is false and confidence is below [INITIAL_CONFIDENCE_THRESHOLD], returns
   * [Decision.WaitForMoreSpeech] so TinyLID gets a longer speech sample before committing.
   * When `force` is true (timeout or user stopped speaking), accepts the prediction only if
   * confident; otherwise falls back to [fallbackCandidate] instead of blindly flipping on noise.
   */
  fun decideInitial(
    prediction: LidPrediction?,
    candidates: List<LanguageChoice>,
    lastDetectedCode: String?,
    activePackFile: String?,
    force: Boolean
  ): Decision {
    val fallback = fallbackCandidate(candidates, lastDetectedCode, activePackFile)
    val matched = matchCandidate(prediction?.code, candidates)

    if (matched != null && prediction != null) {
      if (prediction.probability >= INITIAL_CONFIDENCE_THRESHOLD) {
        return Decision.Pick(matched, confident = true, probability = prediction.probability)
      }
      // If it already matches the user's fallback/prior language with decent confidence (>0.50),
      // no reason to delay streaming unnecessarily.
      if (matched.code.equals(fallback.code, ignoreCase = true) && prediction.probability >= 0.50f) {
        return Decision.Pick(matched, confident = true, probability = prediction.probability)
      }
      if (!force) {
        return Decision.WaitForMoreSpeech
      }
      // Forced (timeout / stop) with weak evidence: stay with prior/fallback unless strongly supported.
      return Decision.Pick(fallback, confident = false, probability = prediction.probability)
    }

    return if (force) {
      Decision.Pick(fallback, confident = false, probability = 0f)
    } else {
      Decision.WaitForMoreSpeech
    }
  }

  /**
   * Decides whether a new sentence after a pause/EOU in the same dictation should switch
   * from [currentLanguage] to a different candidate.
   */
  fun decideMidDictationSwitch(
    prediction: LidPrediction?,
    currentLanguage: LanguageChoice,
    candidates: List<LanguageChoice>,
    speechSamplesInSegment: Int
  ): LanguageChoice? {
    if (prediction == null) return null
    if (speechSamplesInSegment < MID_SWITCH_MIN_SPEECH_SAMPLES) return null
    if (prediction.probability < MID_SWITCH_CONFIDENCE_THRESHOLD) return null
    val matched = matchCandidate(prediction.code, candidates) ?: return null
    if (matched.code.equals(currentLanguage.code, ignoreCase = true) &&
      matched.packFile == currentLanguage.packFile
    ) {
      return null
    }
    return matched
  }

  /**
   * Smooths language detection across segments in an uploaded audio file so brief 1-second
   * interjections inherit the active segment's language unless clearly spoken in another language.
   */
  fun decideFileSegment(
    prediction: LidPrediction?,
    previous: LanguageChoice?,
    candidates: List<LanguageChoice>,
    speechSamples: Int,
    activePackFile: String?
  ): LanguageChoice {
    val fallback = previous ?: fallbackCandidate(candidates, null, activePackFile)
    if (prediction == null) return fallback
    val matched = matchCandidate(prediction.code, candidates) ?: return fallback
    if (previous == null) {
      return if (prediction.probability >= 0.50f) matched else fallback
    }
    if (matched.code.equals(previous.code, ignoreCase = true)) return matched
    return if (speechSamples >= FILE_MIN_SPEECH_SAMPLES &&
      prediction.probability >= FILE_SWITCH_CONFIDENCE_THRESHOLD
    ) {
      matched
    } else {
      previous
    }
  }
}
