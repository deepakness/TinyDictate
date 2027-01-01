package expo.modules.tinyasr.engine

import kotlin.math.sqrt

/**
 * Decides when someone has stopped dictating, as opposed to pausing to think.
 *
 * Counts how long the audio has been silent. Voice is anything clearly above the room's own noise,
 * so speaking softly after a pause keeps dictation going, even before the first word is recognized.
 */
class PauseDetector(private val stopAfterMs: Long, private val sampleRate: Int = 16_000) {
  private var started = false
  private var noise = Float.MAX_VALUE
  private var voice = 0f
  private var silentMs = 0L
  private var wordlessMs = 0L
  private var lastEouProbability = 0.0

  /** Time since something stood out from the noise of the room. */
  private var quietMs = 0L

  /**
   * Notifies the detector of TinyASR's neural end-of-turn probability at a pause.
   * When the speaker clearly finished a sentence (p >= 0.85), auto-stop can react sooner instead
   * of waiting the full thinking pause.
   */
  fun notifyEndOfTurn(probability: Double) {
    lastEouProbability = probability.coerceIn(0.0, 1.0)
  }

  /**
   * No words for so long that nobody seems to be dictating, whatever the microphone picks up. Waits
   * a little when there was a sound just now: it may be someone starting to speak.
   */
  val nothingSaid: Boolean
    get() = (wordlessMs >= stopAfterMs * WORDLESS_FACTOR && quietMs >= STARTING_TO_SPEAK_MS) ||
      wordlessMs >= stopAfterMs * WORDLESS_FACTOR + LONGEST_WAIT_MS

  /** Returns true once it has been silent for long enough. [heardWords]: the text just changed. */
  fun push(chunk: FloatArray, heardWords: Boolean, precomputedRms: Float = -1f): Boolean {
    val ms = chunk.size * 1000L / sampleRate
    val level = if (precomputedRms >= 0f) precomputedRms else levelOf(chunk)
    // Phones often send pure zeros while the microphone starts, which say nothing about the room.
    if (!started && level < NOTHING) {
      wordlessMs += ms
      quietMs += ms
      return nothingSaid
    }
    started = true
    // Follows a drop at once and a rise slowly, so speech itself is never taken for noise.
    // Zero could never rise again, so it has a floor.
    noise = (if (level < noise) level else noise * NOISE_RISE).coerceAtLeast(MIN_NOISE)
    voice = maxOf(level, voice * VOICE_FALL)
    val threshold = (noise * ABOVE_NOISE).coerceAtMost(voice * PART_OF_VOICE).coerceAtLeast(MIN_LEVEL)

    if (heardWords) {
      lastEouProbability = 0.0
    }
    silentMs = if (heardWords || level > threshold) 0L else silentMs + ms
    wordlessMs = if (heardWords) 0L else wordlessMs + ms
    quietMs = if (level > maxOf(noise * ABOVE_NOISE, MIN_LEVEL)) 0L else quietMs + ms

    val effectiveStopMs = if (lastEouProbability >= EOU_CONFIDENT_THRESHOLD) {
      minOf(stopAfterMs, maxOf(EOU_MIN_STOP_MS, stopAfterMs / 2L))
    } else {
      stopAfterMs
    }
    // Music or traffic can be loud without being speech; do not keep listening to it forever.
    return silentMs >= effectiveStopMs || nothingSaid
  }

  private fun levelOf(chunk: FloatArray): Float {
    if (chunk.isEmpty()) return 0f
    var sum = 0.0
    for (s in chunk) sum += s * s
    return sqrt(sum / chunk.size).toFloat()
  }

  companion object {
    /** Long enough to think of the next sentence. */
    const val DEFAULT_STOP_AFTER_MS = 5_000L

    private const val MIN_LEVEL = 0.003f
    private const val MIN_NOISE = 0.0005f
    private const val NOTHING = 0.0001f
    private const val ABOVE_NOISE = 2.5f
    private const val PART_OF_VOICE = 0.35f
    private const val NOISE_RISE = 1.02f
    private const val VOICE_FALL = 0.995f
    const val WORDLESS_FACTOR = 3

    /** Words appear within about two seconds of speech. */
    private const val STARTING_TO_SPEAK_MS = 3_000L
    private const val LONGEST_WAIT_MS = 6_000L
    private const val EOU_CONFIDENT_THRESHOLD = 0.85
    private const val EOU_MIN_STOP_MS = 2_500L
  }
}
