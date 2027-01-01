package expo.modules.tinyasr.engine

/**
 * Pure decision logic for spoken language auto-detection (TinyLID).
 *
 * Covers the start of a dictation and audio files; [LiveLanguageTracker] follows the language after
 * that. Keeps audio-file segment detection so every threshold and fallback path is deterministic and
 * unit-tested without native dependencies.
 */
object AutoDetectPolicy {
  const val SAMPLE_RATE = 16_000

  /** Initial detection waits for ~1.5s of VAD-confirmed speech (or a short pause after 0.6s). */
  const val INITIAL_TARGET_SPEECH_SAMPLES = 24_000
  const val INITIAL_MIN_SPEECH_SAMPLES_ON_PAUSE = 9_600
  const val INITIAL_RETRY_STEP_SAMPLES = 12_800
  const val INITIAL_CONFIDENCE_THRESHOLD = 0.70f
  const val INITIAL_MARGIN_MIN_CONFIDENCE = 0.55f
  const val INITIAL_CLEAR_MARGIN = 4.0f

  /** Audio files are checked one sentence at a time. */
  const val FILE_MIN_SPEECH_SAMPLES = 9_600
  const val FILE_MIN_CHECK_SAMPLES = 8_000
  const val FILE_FIRST_CONFIDENCE_THRESHOLD = 0.50f
  const val FILE_SWITCH_CONFIDENCE_THRESHOLD = 0.68f

  data class LidPrediction(val code: String, val probability: Float)

  /**
   * Result of a single-pass TinyLID analysis (`nativeLidAnalyze`): exact VAD speech sample count
   * plus the full restricted probability distribution over candidates (and `"other"` if present).
   */
  data class LidAnalysis(
    val speechSamples: Int,
    val probabilities: Map<String, Float>
  ) {
    private fun matchedKeyFor(choice: LanguageChoice): String? {
      if (probabilities.containsKey(choice.code)) return choice.code
      probabilities.keys.firstOrNull { it.equals(choice.code, ignoreCase = true) }?.let { return it }
      val base = choice.code.substringBefore('-').substringBefore('_')
      return probabilities.entries
        .filter {
          it.key.equals(base, ignoreCase = true) ||
            it.key.startsWith("$base-", ignoreCase = true) ||
            it.key.startsWith("${base}_", ignoreCase = true)
        }
        .maxByOrNull { it.value }
        ?.key
    }

    fun probabilityFor(choice: LanguageChoice): Float =
      matchedKeyFor(choice)?.let { probabilities[it] } ?: 0f

    /**
     * Returns `(top1, top2)` ranked among [candidates], collapsing spelling/dialect variants that
     * map to the exact same TinyLID acoustic class so they never compete against each other in
     * margin checks.
     */
    fun topTwo(candidates: List<LanguageChoice>): Pair<Pair<LanguageChoice, Float>?, Pair<LanguageChoice, Float>?> {
      if (candidates.isEmpty() || probabilities.isEmpty()) return null to null
      val seenAcousticKeys = HashSet<String>()
      val ranked = ArrayList<Pair<LanguageChoice, Float>>()
      for (choice in candidates) {
        val key = matchedKeyFor(choice) ?: continue
        val p = probabilities[key] ?: continue
        if (p <= 0f) continue
        if (seenAcousticKeys.add(key.lowercase())) {
          ranked.add(choice to p)
        }
      }
      ranked.sortByDescending { it.second }
      return ranked.getOrNull(0) to ranked.getOrNull(1)
    }

    fun topPrediction(candidates: List<LanguageChoice>): LidPrediction? {
      val top = topTwo(candidates).first ?: return null
      return LidPrediction(top.first.code, top.second)
    }
  }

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

  /** Parses `"<speechSamples>|<code1>:<p1>,<code2>:<p2>,..."` from `nativeLidAnalyze`. */
  fun parseAnalysis(raw: String?): LidAnalysis? {
    if (raw.isNullOrBlank()) return null
    val sep = raw.indexOf('|')
    if (sep <= 0) return null
    val speechSamples = raw.substring(0, sep).trim().toIntOrNull() ?: return null
    val body = raw.substring(sep + 1).trim()
    if (body.isEmpty()) return LidAnalysis(speechSamples.coerceAtLeast(0), emptyMap())
    val probs = LinkedHashMap<String, Float>()
    for (entry in body.split(',')) {
      val colon = entry.indexOf(':')
      if (colon <= 0) continue
      val code = entry.substring(0, colon).trim()
      val prob = entry.substring(colon + 1).trim().toFloatOrNull() ?: continue
      if (code.isNotEmpty()) {
        probs[code] = prob.coerceIn(0f, 1f)
      }
    }
    return LidAnalysis(speechSamples.coerceAtLeast(0), probs)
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
   * Margin-aware initial language decision using the full [LidAnalysis] probability distribution.
   *
   * A clear top-1/top-2 ratio (e.g. 0.58 vs 0.03) confirms faster than an ambiguous lead (0.68 vs
   * 0.30), while [contextText] disambiguates same-sound script variants (e.g. Latin vs Cyrillic).
   */
  fun decideInitialFromAnalysis(
    analysis: LidAnalysis?,
    candidates: List<LanguageChoice>,
    lastDetectedCode: String?,
    activePackFile: String?,
    force: Boolean,
    contextText: String? = null
  ): Decision {
    val fallback = fallbackCandidate(candidates, lastDetectedCode, activePackFile)
    if (analysis == null) {
      return if (force) Decision.Pick(fallback, confident = false, probability = 0f)
      else Decision.WaitForMoreSpeech
    }
    val (top1, top2) = analysis.topTwo(candidates)
    if (top1 == null) {
      return if (force) Decision.Pick(fallback, confident = false, probability = 0f)
      else Decision.WaitForMoreSpeech
    }
    val matched = ScriptPrior.disambiguateScriptVariant(top1.first, candidates, contextText)
    val p1 = top1.second
    val p2 = top2?.second ?: 0f
    val margin = p1 / maxOf(p2, 0.01f)
    val isPrior = matched.code.equals(fallback.code, ignoreCase = true)

    val confident = when {
      p1 >= INITIAL_CONFIDENCE_THRESHOLD && (margin >= 2.0f || p1 >= 0.80f) -> true
      p1 >= INITIAL_MARGIN_MIN_CONFIDENCE && margin >= INITIAL_CLEAR_MARGIN -> true
      isPrior && p1 >= 0.48f && margin >= 1.5f -> true
      else -> false
    }
    if (confident) {
      return Decision.Pick(matched, confident = true, probability = p1)
    }
    if (!force) {
      return Decision.WaitForMoreSpeech
    }
    // Forced on timeout/stop: accept a non-prior winner if it strongly beats the prior.
    val priorProb = analysis.probabilityFor(fallback)
    return if (p1 >= 0.55f && p1 >= priorProb * 2.5f) {
      Decision.Pick(matched, confident = false, probability = p1)
    } else {
      Decision.Pick(fallback, confident = false, probability = p1)
    }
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
      return if (prediction.probability >= FILE_FIRST_CONFIDENCE_THRESHOLD) matched else fallback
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
