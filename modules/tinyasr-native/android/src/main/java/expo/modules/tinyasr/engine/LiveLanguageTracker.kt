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
  private var rival: LanguageChoice? = null
  private var rivalVotes = 0

  /** Adds audio that was just given to the recognizer. Returns a switch when the language changed. */
  fun push(pcm: FloatArray, current: LanguageChoice): Switch? {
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

    val start = quietestChunk(maxOf(from, nextIndex - MAX_REWIND_CHUNKS))
    val replay = recent.filter { it.index >= start }
    languageStart = start
    rival = null
    rivalVotes = 0
    return Switch(heard, prediction.probability, replay.first().startSample, replay.map { it.pcm })
  }

  /** Words rarely change language in the middle, so cut where the voice is quietest. */
  private fun quietestChunk(earliest: Int): Int {
    val first = maxOf(earliest, recent.first().index)
    val last = maxOf(first, nextIndex - MIN_REWIND_CHUNKS - 1)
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

    /**
     * True when [current] already writes what is spoken in [heard]. The Hindi model writes English
     * words and whole English sentences correctly, and people mix the two constantly, so leaving
     * it for English would only add mistakes at every change.
     */
    fun isCovered(current: LanguageChoice, heard: LanguageChoice): Boolean =
      (current.code.equals(heard.code, ignoreCase = true) && current.packFile == heard.packFile) ||
        (current.code.equals("hi", ignoreCase = true) && heard.code.equals("en", ignoreCase = true))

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
