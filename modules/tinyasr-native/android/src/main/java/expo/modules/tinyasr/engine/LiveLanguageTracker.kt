package expo.modules.tinyasr.engine

import kotlin.math.sqrt

/**
 * Follows the spoken language while someone is dictating, also inside a sentence.
 *
 * Every [CHECK_STEP_CHUNKS] chunks of speech it identifies the language of the last two seconds.
 * When another language wins twice in a row, it looks back for the quietest moment around the
 * change, so the caller can redo everything from there in the new language.
 *
 * It never waits for the recognizer to end a sentence: a model listening to the wrong language
 * often does not notice the end, and some packs (Hindi) have no end-of-sentence detection at all.
 *
 * The Hindi model usually writes English too (see [isCovered]), but now and then it writes nothing for
 * a whole English sentence. Speech that brings no new words is therefore redone in English. From there
 * it returns to Hindi easily, since little is lost if that is wrong.
 *
 * Not thread-safe. Free of Android and native code, so the rules are covered by unit tests.
 */
internal class LiveLanguageTracker(
  private val candidates: List<LanguageChoice>,
  private val detect: (FloatArray) -> AutoDetectPolicy.LidPrediction?,
  private val speechSamples: (FloatArray) -> Int
) {
  /** Redo [replay] in [choice]; it starts [startSample] samples into the dictation. */
  class Switch(
    val choice: LanguageChoice,
    val probability: Float,
    val startSample: Long,
    val replay: List<FloatArray>
  )

  private class Chunk(val index: Int, val startSample: Long, val pcm: FloatArray, val level: Float)

  /** The text had [words] words from chunk [index] on, when [spoken] chunks had been spoken. */
  private class Growth(val words: Int, val index: Int, val spoken: Int)

  private val recent = ArrayDeque<Chunk>()
  private var nextIndex = 0
  private var nextSample = 0L

  /** First chunk that belongs to the current language: earlier audio must not count against it. */
  private var languageStart = 0

  /** Where the current stretch of speech began, after a clear pause. */
  private var utteranceStart = 0
  private var spokenChunks = 0
  private var checkedAt = 0
  private var quietChunks = 0

  /** When the words on the screen appeared. Words that were taken back are not in here. */
  private val growths = arrayListOf(Growth(0, 0, 0))

  /** Switched only because Hindi did not write the English that was spoken. */
  private var borrowed = false
  private var rival: LanguageChoice? = null
  private var rivalVotes = 0

  /**
   * Adds audio that was just given to the recognizer. Returns a switch when the language changed.
   * [wordCount]: how many words the recognizer has written so far.
   */
  fun push(pcm: FloatArray, current: LanguageChoice, wordCount: Int): Switch? {
    val chunk = Chunk(nextIndex++, nextSample, pcm, rms(pcm))
    nextSample += pcm.size
    recent.addLast(chunk)
    if (recent.size > KEEP_CHUNKS) recent.removeFirst()

    // Relative to the speaker's own level, so quiet microphones work too.
    val loudest = recent.maxOf { it.level }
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
    return if (due || utteranceOver) check(current, utteranceOver) else null
  }

  /** Last look when dictation stops right after speech, before the pause that [push] waits for. */
  fun finish(current: LanguageChoice): Switch? =
    if (spokenChunks == 0 || quietChunks >= UTTERANCE_END_CHUNKS) null else check(current, utteranceOver = true)

  private fun check(current: LanguageChoice, utteranceOver: Boolean): Switch? {
    val from = maxOf(languageStart, utteranceStart)
    if (nextIndex - from < MIN_CHUNKS) return null
    checkedAt = spokenChunks

    val windowStart = maxOf(from, nextIndex - WINDOW_CHUNKS - if (utteranceOver) UTTERANCE_END_CHUNKS else 0)
    val window = join(recent.filter { it.index >= windowStart })
    val needed = if (utteranceOver) MIN_SPEECH_WHOLE_UTTERANCE else MIN_SPEECH
    if (speechSamples(window) < needed) return null

    val prediction = detect(window)
    val heard = AutoDetectPolicy.matchCandidate(prediction?.code, candidates)
    if (prediction != null && heard != null && !isSame(current, heard) && isCovered(current, heard) &&
      isUnwritten(prediction.probability)
    ) {
      // Start over from where the words stopped, which is where the other language began.
      val grown = growths.last().index
      val earliest = maxOf(from, nextIndex - KEEP_CHUNKS, grown - GROWTH_MARGIN_CHUNKS)
      val start = quietestChunk(earliest, grown + GROWTH_MARGIN_CHUNKS)
      return switchFrom(start, heard, prediction.probability).also { borrowed = true }
    }
    if (prediction != null && heard != null && borrowed && utteranceOver && !isSame(current, heard) &&
      isCovered(heard, current) && prediction.probability >= CONFIDENCE_RETURN
    ) {
      return switchFrom(maxOf(from, nextIndex - KEEP_CHUNKS), heard, prediction.probability)
    }
    if (prediction == null || heard == null || prediction.probability < CONFIDENCE ||
      isCovered(current, heard)
    ) {
      rival = null
      rivalVotes = 0
      return null
    }
    val wholeUtterance = utteranceOver && windowStart == utteranceStart
    val votes = if (wholeUtterance && prediction.probability >= CONFIDENCE_WHOLE_UTTERANCE) 2 else 1
    rivalVotes = votes + if (rival == heard) rivalVotes else 0
    rival = heard
    if (rivalVotes < 2) return null

    return switchFrom(quietestChunk(maxOf(from, nextIndex - MAX_REWIND_CHUNKS)), heard, prediction.probability)
  }

  private fun switchFrom(start: Int, choice: LanguageChoice, probability: Float): Switch {
    val replay = recent.filter { it.index >= start }
    languageStart = start
    rival = null
    rivalVotes = 0
    borrowed = false
    growths.clear()
    growths.add(Growth(0, nextIndex - 1, spokenChunks))
    return Switch(choice, probability, replay.first().startSample, replay.map { it.pcm })
  }

  private fun isUnwritten(probability: Float): Boolean {
    val unwritten = spokenChunks - growths.last().spoken
    return (unwritten >= UNWRITTEN_CHUNKS && probability >= CONFIDENCE_UNWRITTEN) ||
      (unwritten >= LONG_UNWRITTEN_CHUNKS && probability >= CONFIDENCE_LONG_UNWRITTEN)
  }

  /** Words rarely change language in the middle, so cut where the voice is quietest. */
  private fun quietestChunk(earliest: Int, latest: Int = nextIndex): Int {
    val first = maxOf(earliest, recent.first().index)
    val last = maxOf(first, minOf(latest, nextIndex - MIN_REWIND_CHUNKS - 1))
    val base = recent.first().index
    return (first..last).minBy { recent[it - base].level + recent[minOf(it + 1, nextIndex - 1) - base].level }
  }

  internal companion object {
    // Chunks are 100 ms, see AudioCapture. Values were tuned on mixed English and Hindi speech.
    const val CHECK_STEP_CHUNKS = 3
    const val WINDOW_CHUNKS = 20
    const val KEEP_CHUNKS = 40
    const val MIN_CHUNKS = 8
    const val MAX_REWIND_CHUNKS = 32
    const val MIN_REWIND_CHUNKS = 8
    const val UTTERANCE_END_CHUNKS = 5
    const val NEW_UTTERANCE_QUIET_CHUNKS = 7
    const val MIN_SPEECH = 16_000
    const val MIN_SPEECH_WHOLE_UTTERANCE = 11_200
    const val CONFIDENCE = 0.80f
    const val CONFIDENCE_WHOLE_UTTERANCE = 0.85f

    /** Without any words on the screen there is little to lose, so weaker evidence is enough. */
    const val UNWRITTEN_CHUNKS = 12
    const val CONFIDENCE_UNWRITTEN = 0.60f
    const val LONG_UNWRITTEN_CHUNKS = 20
    const val CONFIDENCE_LONG_UNWRITTEN = 0.20f
    const val GROWTH_MARGIN_CHUNKS = 6
    const val CONFIDENCE_RETURN = 0.60f

    /**
     * True when [current] already writes what is spoken in [heard]. The Hindi model writes English
     * words and whole English sentences correctly, and people mix the two constantly, so leaving
     * it for English would only add mistakes at every change.
     */
    fun isCovered(current: LanguageChoice, heard: LanguageChoice): Boolean =
      isSame(current, heard) ||
        (current.code.equals("hi", ignoreCase = true) && heard.code.equals("en", ignoreCase = true))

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
