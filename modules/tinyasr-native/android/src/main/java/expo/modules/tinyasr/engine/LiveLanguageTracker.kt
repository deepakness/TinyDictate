package expo.modules.tinyasr.engine

import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Follows the spoken language while someone is dictating, also inside a sentence.
 *
 * Supports both:
 * - Single-pass analysis via [withAnalyzer] (one Silero VAD + one TinyLID encoder pass returning
 *   the full restricted probability vector), plus split [prepareCheck] / [applyAnalysis] so neural
 *   LID can execute asynchronously off the ASR thread without blocking live partials.
 * - Legacy `(detect, speechSamples)` constructor for backwards compatibility with existing tests.
 *
 * Uses sequential CUSUM log-likelihood accumulation over candidate probabilities to detect
 * mid-sentence switches promptly and estimate the exact change-point, snapping the rewind boundary
 * to quiet dips and known ASR word boundaries.
 *
 * Not thread-safe. Free of Android and native code, so the rules are covered by unit tests.
 */
internal class LiveLanguageTracker private constructor(
  private val candidates: List<LanguageChoice>,
  private val detectLegacy: ((FloatArray, List<LanguageChoice>) -> AutoDetectPolicy.LidPrediction?)?,
  private val speechSamplesLegacy: ((FloatArray) -> Int)?,
  private val analyzeSinglePass: ((FloatArray, List<LanguageChoice>, Boolean) -> AutoDetectPolicy.LidAnalysis?)?
) {
  /** Legacy constructor preserved for unit tests and single-score callers. */
  constructor(
    candidates: List<LanguageChoice>,
    detect: (FloatArray, List<LanguageChoice>) -> AutoDetectPolicy.LidPrediction?,
    speechSamples: (FloatArray) -> Int
  ) : this(candidates, detect, speechSamples, null)

  /** Redo [replay] in [choice]; it starts [startSample] samples into the dictation. */
  class Switch(
    val choice: LanguageChoice,
    val probability: Float,
    val startSample: Long,
    val replay: List<FloatArray>
  )

  /** Self-contained audio window snapshot that can be analyzed on a background thread. */
  class CheckRequest(
    val generation: Int,
    val window: FloatArray,
    val windowStart: Int,
    val from: Int,
    val utteranceOver: Boolean,
    val exact: Boolean,
    val current: LanguageChoice
  )

  private class Chunk(val index: Int, val startSample: Long, val pcm: FloatArray, val level: Float)

  /** The text had [words] words from chunk [index] on, when [spoken] chunks had been spoken. */
  private class Growth(val words: Int, val index: Int, val spoken: Int)

  private val recent = ArrayDeque<Chunk>()
  private var nextIndex = 0
  private var nextSample = 0L

  /** Incremented on every language switch so stale async LID results are ignored. */
  private var generation = 0

  /** First chunk that belongs to the current language: earlier audio must not count against it. */
  private var languageStart = 0

  /** Where the current stretch of speech began, after a clear pause. */
  private var utteranceStart = 0
  private var spokenChunks = 0
  private var checkedAt = 0
  private var quietChunks = 0

  /** Latest ASR word-end sample index, used to avoid slicing words mid-syllable on rewind. */
  private var lastWordEndChunk = -1

  /** When the words on the screen appeared. Words that were taken back are not in here. */
  private val growths = arrayListOf(Growth(0, 0, 0))

  /** Switched only because Hindi did not write the English that was spoken. */
  private var borrowed = false
  private var rival: LanguageChoice? = null
  private var rivalVotes = 0

  /** The language that was far likelier than the current one in the last [farVotes] checks. */
  private var far: LanguageChoice? = null
  private var farVotes = 0
  private var farSince = 0

  /** Hindi instead of the current language, or English instead of Hindi, in every check since [sentenceSince]. */
  private var sentence: LanguageChoice? = null
  private var sentenceSince = 0

  /** Sequential CUSUM log-likelihood scores and onset chunks per rival candidate code. */
  private val cusumScores = HashMap<String, Float>()
  private val cusumStarts = HashMap<String, Int>()

  /**
   * Adds audio that was just given to the recognizer and synchronously evaluates if a check is due.
   * Returns a [Switch] when the language changed.
   */
  fun push(
    pcm: FloatArray,
    current: LanguageChoice,
    wordCount: Int,
    rmsLevel: Float = rms(pcm),
    lastWordEndSample: Long = -1L
  ): Switch? {
    val req = pushAndPrepareCheck(pcm, current, wordCount, rmsLevel, lastWordEndSample) ?: return null
    val analysis = runAnalysis(req)
    return applyAnalysis(req, analysis, current)
  }

  /**
   * Records a new chunk and returns a [CheckRequest] if LID should be evaluated now.
   * Callers can run LID off-thread and deliver the result back via [applyAnalysis].
   */
  fun pushAndPrepareCheck(
    pcm: FloatArray,
    current: LanguageChoice,
    wordCount: Int,
    rmsLevel: Float = rms(pcm),
    lastWordEndSample: Long = -1L
  ): CheckRequest? {
    val chunk = Chunk(nextIndex++, nextSample, pcm, rmsLevel)
    nextSample += pcm.size
    recent.addLast(chunk)
    if (recent.size > SENTENCE_KEEP_CHUNKS) recent.removeFirst()

    if (lastWordEndSample > 0L) {
      val endChunk = (lastWordEndSample / pcm.size.coerceAtLeast(1)).toInt()
      if (endChunk > lastWordEndChunk) lastWordEndChunk = endChunk
    }

    // Relative to the speaker's own level, so quiet microphones work too.
    val loudest = recent.takeLast(KEEP_CHUNKS).maxOf { it.level }
    if (chunk.level > maxOf(SpeechGate.MIN_LEVEL, SpeechGate.LOUD_SHARE * loudest)) {
      if (quietChunks >= NEW_UTTERANCE_QUIET_CHUNKS) {
        utteranceStart = maxOf(0, chunk.index - 2)
        checkedAt = spokenChunks
      }
      spokenChunks++
      quietChunks = 0
    } else {
      quietChunks++
    }

    // The recognizer often changes its mind about the last words, which is no sign of new ones.
    while (growths.last().words > wordCount) growths.removeAt(growths.lastIndex)
    if (wordCount > growths.last().words) growths.add(Growth(wordCount, chunk.index, spokenChunks))

    // A short answer may be over before two checks fit, so look once more at the pause after it.
    val utteranceOver = quietChunks == UTTERANCE_END_CHUNKS
    val due = quietChunks == 0 && spokenChunks - checkedAt >= CHECK_STEP_CHUNKS
    return if (due || utteranceOver) buildCheckRequest(current, utteranceOver) else null
  }

  /** Last look when dictation stops right after speech, before the pause that [push] waits for. */
  fun finish(current: LanguageChoice): Switch? {
    if (spokenChunks == 0 || quietChunks >= UTTERANCE_END_CHUNKS) return null
    val req = buildCheckRequest(current, utteranceOver = true) ?: return null
    val analysis = runAnalysis(req)
    return applyAnalysis(req, analysis, current)
  }

  /** Prepares a check request for [finish] without running LID synchronously. */
  fun prepareFinishCheck(current: LanguageChoice): CheckRequest? {
    if (spokenChunks == 0 || quietChunks >= UTTERANCE_END_CHUNKS) return null
    return buildCheckRequest(current, utteranceOver = true)
  }

  /** Rewinds and replays everything from the start of the dictation (for speculative initial switch). */
  fun switchFromStart(choice: LanguageChoice, probability: Float): Switch? {
    val first = recent.firstOrNull() ?: return null
    return switchFrom(first.index, choice, probability)
  }

  /** Resets language tracking after an external switch while keeping the buffered audio ring. */
  fun markExternalSwitch(atChunkIndex: Int = nextIndex) {
    generation++
    languageStart = atChunkIndex
    rival = null
    rivalVotes = 0
    far = null
    farVotes = 0
    sentence = null
    borrowed = false
    cusumScores.clear()
    cusumStarts.clear()
    growths.clear()
    growths.add(Growth(0, maxOf(0, nextIndex - 1), spokenChunks))
  }

  private fun buildCheckRequest(current: LanguageChoice, utteranceOver: Boolean): CheckRequest? {
    val from = maxOf(languageStart, utteranceStart)
    if (nextIndex - from < MIN_CHUNKS) return null
    checkedAt = spokenChunks

    // Use a tighter 1.4 s trailing window for single-pass fast checks during active speech to cut
    // cross-language dilution during rapid mid-sentence switching; use full 2.0 s on utterance end.
    val baseWindow = if (analyzeSinglePass != null && !utteranceOver) FAST_WINDOW_CHUNKS else WINDOW_CHUNKS
    val windowStart = maxOf(from, nextIndex - baseWindow - if (utteranceOver) UTTERANCE_END_CHUNKS else 0)
    val window = join(recent.filter { it.index >= windowStart })
    return CheckRequest(
      generation = generation,
      window = window,
      windowStart = windowStart,
      from = from,
      utteranceOver = utteranceOver,
      exact = utteranceOver,
      current = current
    )
  }

  private fun runAnalysis(req: CheckRequest): AutoDetectPolicy.LidAnalysis? {
    analyzeSinglePass?.let { return it(req.window, candidates, req.exact) }
    val speech = speechSamplesLegacy?.invoke(req.window) ?: return null
    val needed = if (req.utteranceOver) MIN_SPEECH_WHOLE_UTTERANCE else MIN_SPEECH
    if (speech < needed) return AutoDetectPolicy.LidAnalysis(speech, emptyMap())
    val pred = detectLegacy?.invoke(req.window, candidates)
      ?: return AutoDetectPolicy.LidAnalysis(speech, emptyMap())
    val probs = LinkedHashMap<String, Float>()
    probs[pred.code] = pred.probability
    val heard = AutoDetectPolicy.matchCandidate(pred.code, candidates)
    if (heard != null && !isSame(req.current, heard) && pred.probability >= CONFIDENCE_FAR_LIKELIER) {
      val ofCurrent = detectLegacy.invoke(req.window, listOf(req.current))?.probability ?: 0f
      probs[req.current.code] = ofCurrent
    }
    return AutoDetectPolicy.LidAnalysis(speech, probs)
  }

  /** Applies an analysis result (sync or async) to decide whether to switch languages. */
  fun applyAnalysis(
    req: CheckRequest,
    analysis: AutoDetectPolicy.LidAnalysis?,
    current: LanguageChoice
  ): Switch? {
    if (req.generation != generation || !isSame(req.current, current)) return null
    if (analysis == null) return null

    val needed = when {
      req.utteranceOver -> MIN_SPEECH_WHOLE_UTTERANCE
      analyzeSinglePass != null -> MIN_SPEECH_FAST
      else -> MIN_SPEECH
    }
    if (analysis.speechSamples < needed) return null

    val prediction = analysis.topPrediction(candidates)
    val heard = AutoDetectPolicy.matchCandidate(prediction?.code, candidates)
    val pCurrent = analysis.probabilityFor(current)
    val share = if (prediction != null && heard != null && !isCovered(current, heard) &&
      prediction.probability >= CONFIDENCE_FAR_LIKELIER
    ) {
      val denom = prediction.probability + pCurrent
      if (denom > 0f) prediction.probability / denom else 0f
    } else {
      0f
    }

    countFarLikelier(heard, share)
    if (heard == null || isSame(current, heard) || !(isHindi(heard) || (isHindi(current) && isEnglish(heard)))) {
      sentence = null
    } else if (heard != sentence) {
      sentence = heard
      sentenceSince = nextIndex - 1
    }
    val cusumWinner = updateCusum(analysis, current, req.utteranceOver)

    // First, because this knows where the sentence began. The others may redo only its end.
    if (prediction != null && heard != null && heard == sentence && req.utteranceOver &&
      isClearSentence(heard, prediction.probability, pCurrent)
    ) {
      val earliest = maxOf(req.from, nextIndex - SENTENCE_KEEP_CHUNKS, sentenceSince - WINDOW_CHUNKS)
      return switchFrom(quietestChunk(earliest, sentenceSince - FAR_LIKELIER_MIN_CHUNKS), heard, prediction.probability)
    }
    if (prediction != null && heard != null && !isSame(current, heard) && isUnwritten(prediction.probability, share)) {
      val covered = isCovered(current, heard)
      val grown = growths.last().index
      val earliest = maxOf(req.from, nextIndex - KEEP_CHUNKS, grown - GROWTH_MARGIN_CHUNKS)
      val start = if (covered) {
        quietestChunk(earliest, grown + GROWTH_MARGIN_CHUNKS)
      } else {
        quietestChunk(earliest)
      }
      return switchFrom(start, heard, prediction.probability).also { borrowed = covered }
    }
    if (prediction != null && heard != null && borrowed && req.utteranceOver && !isSame(current, heard) &&
      isCovered(heard, current) && prediction.probability >= CONFIDENCE_RETURN
    ) {
      return switchFrom(maxOf(req.from, nextIndex - KEEP_CHUNKS), heard, prediction.probability)
    }
    if (prediction != null && heard != null && farVotes >= FAR_LIKELIER_VOTES - if (req.utteranceOver) 1 else 0) {
      val earliest = maxOf(req.from, nextIndex - KEEP_CHUNKS, farSince - WINDOW_CHUNKS)
      return switchFrom(quietestChunk(earliest, farSince - FAR_LIKELIER_MIN_CHUNKS), heard, prediction.probability)
    }
    if (cusumWinner != null) {
      val (choice, prob, onset) = cusumWinner
      val earliest = maxOf(req.from, nextIndex - MAX_REWIND_CHUNKS, onset - CUSUM_REWIND_PAD_CHUNKS)
      val latest = maxOf(earliest, minOf(onset + 2, nextIndex - MIN_REWIND_CHUNKS - 1))
      return switchFrom(quietestChunk(earliest, latest), choice, prob)
    }
    if (prediction == null || heard == null || prediction.probability < CONFIDENCE ||
      isCovered(current, heard)
    ) {
      rival = null
      rivalVotes = 0
      return null
    }
    val wholeUtterance = req.utteranceOver && req.windowStart == utteranceStart
    val votes = if (wholeUtterance && prediction.probability >= CONFIDENCE_WHOLE_UTTERANCE) 2 else 1
    rivalVotes = votes + if (rival == heard) rivalVotes else 0
    rival = heard
    if (rivalVotes < 2) return null

    return switchFrom(quietestChunk(maxOf(req.from, nextIndex - MAX_REWIND_CHUNKS)), heard, prediction.probability)
  }

  private data class CusumHit(val choice: LanguageChoice, val probability: Float, val onsetChunk: Int)

  /**
   * Sequential CUSUM change-point detector over full restricted probabilities.
   * Only active in single-pass mode where all candidate probabilities are available accurately.
   */
  private fun updateCusum(
    analysis: AutoDetectPolicy.LidAnalysis,
    current: LanguageChoice,
    utteranceOver: Boolean
  ): CusumHit? {
    if (analyzeSinglePass == null) return null
    val pCur = analysis.probabilityFor(current)
    var bestHit: CusumHit? = null
    val threshold = if (utteranceOver) CUSUM_THRESHOLD * 0.75f else CUSUM_THRESHOLD

    for (candidate in candidates) {
      if (isCovered(current, candidate)) continue
      // Mixed English with Indian names often scores moderately as Hindi; keep Hindi on high-confidence path.
      if (isHindi(candidate) && analysis.probabilityFor(candidate) < CONFIDENCE) {
        cusumScores.remove(candidate.code)
        cusumStarts.remove(candidate.code)
        continue
      }
      val pCand = analysis.probabilityFor(candidate)
      val prev = cusumScores[candidate.code] ?: 0f
      val llr = if (pCand >= CONFIDENCE_FAR_LIKELIER) {
        ln(((pCand + 0.01f) / (pCur + 0.01f)).toDouble()).toFloat() - CUSUM_DRIFT
      } else {
        -CUSUM_DRIFT
      }
      val next = maxOf(0f, prev + llr)
      if (next <= 0f) {
        cusumScores.remove(candidate.code)
        cusumStarts.remove(candidate.code)
      } else {
        if (prev == 0f) {
          cusumStarts[candidate.code] = maxOf(languageStart, nextIndex - FAST_WINDOW_CHUNKS)
        }
        cusumScores[candidate.code] = next
        if (next >= threshold && (bestHit == null || pCand > bestHit.probability)) {
          bestHit = CusumHit(candidate, pCand, cusumStarts[candidate.code] ?: (nextIndex - FAST_WINDOW_CHUNKS))
        }
      }
    }
    return bestHit
  }

  private fun switchFrom(start: Int, choice: LanguageChoice, probability: Float): Switch {
    val replay = recent.filter { it.index >= start }
    generation++
    languageStart = start
    rival = null
    rivalVotes = 0
    far = null
    farVotes = 0
    sentence = null
    borrowed = false
    cusumScores.clear()
    cusumStarts.clear()
    growths.clear()
    growths.add(Growth(0, maxOf(0, nextIndex - 1), spokenChunks))
    return Switch(choice, probability, replay.first().startSample, replay.map { it.pcm })
  }

  private fun countFarLikelier(heard: LanguageChoice?, share: Float) {
    // Indian names and sentences with English words in them sound like Hindi to the detector.
    if (heard == null || share < FAR_LIKELIER_SHARE || isHindi(heard)) {
      far = null
      farVotes = 0
      return
    }
    if (heard != far) {
      far = heard
      farVotes = 0
      farSince = nextIndex - 1
    }
    farVotes++
  }

  private fun isHindi(choice: LanguageChoice) = choice.code.equals("hi", ignoreCase = true)

  private fun isEnglish(choice: LanguageChoice) =
    choice.code.substringBefore('-').substringBefore('_').equals("en", ignoreCase = true)

  /**
   * Over a microphone Hindi often scores well below [CONFIDENCE], and so does English with Indian
   * names. Only in real Hindi is English next to impossible over the whole sentence. The other way
   * is easier: Hindi with English words in it never sounds like English.
   */
  private fun isClearSentence(heard: LanguageChoice, probability: Float, ofCurrent: Float): Boolean {
    val hindi = isHindi(heard)
    val ratio = if (hindi) HINDI_SENTENCE_RATIO else ENGLISH_SENTENCE_RATIO
    return probability >= (if (hindi) CONFIDENCE_HINDI_SENTENCE else CONFIDENCE_ENGLISH_SENTENCE) &&
      probability + RATIO_FLOOR >= ratio * (ofCurrent + RATIO_FLOOR)
  }

  private fun isUnwritten(probability: Float, share: Float): Boolean {
    val unwritten = spokenChunks - growths.last().spoken
    return unwritten >= UNWRITTEN_CHUNKS &&
      (probability >= CONFIDENCE_UNWRITTEN ||
        (unwritten >= LONG_UNWRITTEN_CHUNKS && probability >= CONFIDENCE_LONG_UNWRITTEN) ||
        share >= UNWRITTEN_SHARE)
  }

  /**
   * Words rarely change language in the middle, so cut where the voice is quietest, preferring
   * a known completed ASR word boundary when one sits within the quiet search window.
   */
  private fun quietestChunk(earliest: Int, latest: Int = nextIndex): Int {
    val first = maxOf(earliest, recent.first().index)
    val last = maxOf(first, minOf(latest, nextIndex - MIN_REWIND_CHUNKS - 1))
    val base = recent.first().index
    var bestIdx = first
    var bestScore = Float.MAX_VALUE
    for (idx in first..last) {
      val energy = recent[idx - base].level + recent[minOf(idx + 1, nextIndex - 1) - base].level
      val wordBoundaryBonus = if (lastWordEndChunk in first..last && kotlin.math.abs(idx - lastWordEndChunk) <= 1) {
        0.75f
      } else {
        1.0f
      }
      val score = energy * wordBoundaryBonus
      if (score < bestScore) {
        bestScore = score
        bestIdx = idx
      }
    }
    return bestIdx
  }

  internal companion object {
    fun withAnalyzer(
      candidates: List<LanguageChoice>,
      analyze: (FloatArray, List<LanguageChoice>, Boolean) -> AutoDetectPolicy.LidAnalysis?
    ): LiveLanguageTracker = LiveLanguageTracker(candidates, null, null, analyze)

    // Chunks are 100 ms, see AudioCapture. Values were tuned on speech that changes between 18 languages.
    const val CHECK_STEP_CHUNKS = 3
    const val FAST_WINDOW_CHUNKS = 14
    const val WINDOW_CHUNKS = 20
    const val KEEP_CHUNKS = 40
    const val MIN_CHUNKS = 8
    const val MAX_REWIND_CHUNKS = 32
    const val MIN_REWIND_CHUNKS = 8
    const val UTTERANCE_END_CHUNKS = 5
    const val NEW_UTTERANCE_QUIET_CHUNKS = 7
    const val MIN_SPEECH = 16_000
    const val MIN_SPEECH_FAST = 11_200
    const val MIN_SPEECH_WHOLE_UTTERANCE = 11_200
    const val CONFIDENCE = 0.80f
    const val CONFIDENCE_WHOLE_UTTERANCE = 0.85f

    /** CUSUM sequential log-likelihood parameters (~5.2x odds ratio drift, triggers on sustained rival). */
    const val CUSUM_DRIFT = 1.65f
    const val CUSUM_THRESHOLD = 3.2f
    const val CUSUM_REWIND_PAD_CHUNKS = 4

    /** Without any words on the screen there is little to lose, so weaker evidence is enough. */
    const val UNWRITTEN_CHUNKS = 12
    const val CONFIDENCE_UNWRITTEN = 0.60f
    const val LONG_UNWRITTEN_CHUNKS = 20
    const val CONFIDENCE_LONG_UNWRITTEN = 0.20f
    const val CONFIDENCE_FAR_LIKELIER = 0.15f
    const val UNWRITTEN_SHARE = 0.90f
    const val FAR_LIKELIER_SHARE = 0.85f
    const val FAR_LIKELIER_VOTES = 4
    const val FAR_LIKELIER_MIN_CHUNKS = 4
    const val GROWTH_MARGIN_CHUNKS = 6
    const val CONFIDENCE_RETURN = 0.60f

    /** A sentence that is over, see [isClearSentence]. It is redone from its start, up to 8 s back. */
    const val CONFIDENCE_HINDI_SENTENCE = 0.50f
    const val HINDI_SENTENCE_RATIO = 60f
    const val CONFIDENCE_ENGLISH_SENTENCE = 0.40f
    const val ENGLISH_SENTENCE_RATIO = 10f
    const val RATIO_FLOOR = 0.001f
    const val SENTENCE_KEEP_CHUNKS = 80

    /**
     * True when [current] already writes what is spoken in [heard], or when both are spelling /
     * dialect variants of the same spoken language that TinyLID cannot distinguish acoustically
     * (e.g. `uz-Latn` vs `uz-Cyrl`, `zh-Hans` vs `zh-Hant`, `sr` vs `sr_latn`, `ar` vs `ar-EG`;
     * Kurdish `ku-Sorani` and `ku-Kurmanji` are acoustically distinct in TinyLID and excluded).
     */
    fun isCovered(current: LanguageChoice, heard: LanguageChoice): Boolean {
      if (isSame(current, heard)) return true
      if (current.code.equals("hi", ignoreCase = true) && heard.code.equals("en", ignoreCase = true)) {
        return true
      }
      val curBase = current.code.lowercase().substringBefore('-').substringBefore('_')
      val heardBase = heard.code.lowercase().substringBefore('-').substringBefore('_')
      return current.packFile == heard.packFile && curBase == heardBase && curBase != "ku"
    }

    private fun isSame(a: LanguageChoice, b: LanguageChoice): Boolean =
      a.code.equals(b.code, ignoreCase = true) && a.packFile == b.packFile

    private fun join(chunks: List<Chunk>): FloatArray {
      val out = FloatArray(chunks.sumOf { it.pcm.size })
      var at = 0
      for (c in chunks) {
        c.pcm.copyInto(out, at)
        at += c.pcm.size
      }
      return out
    }

    private fun rms(pcm: FloatArray): Float {
      if (pcm.isEmpty()) return 0f
      var sum = 0.0
      for (s in pcm) sum += (s * s).toDouble()
      return sqrt(sum / pcm.size).toFloat()
    }
  }
}
