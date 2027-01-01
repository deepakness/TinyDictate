package expo.modules.tinyasr.file

import expo.modules.tinyasr.engine.LanguageChoice

/**
 * A span with the language to write it in. [heard]: the language it sounded like, and [speechSamples]:
 * how much of it is speech, when those were checked.
 */
internal class SpokenSpan(
  val audio: AudioSpan,
  val choice: LanguageChoice,
  val heard: LanguageChoice? = null,
  val speechSamples: Int? = null
)

/** Consecutive spans in one language, recognized in one go and independently of all others. */
internal class AudioPiece(val spans: List<SpokenSpan>) {
  val choice: LanguageChoice get() = spans.first().choice
  val startSample: Long get() = spans.first().audio.startSample
  val endSample: Long get() = spans.last().audio.endSample
}

/**
 * Groups spans into pieces that can be recognized at the same time.
 *
 * Longer pieces keep more context and paragraphs, so they are only as short as needed to keep every
 * worker busy. The first ones are short to show text soon.
 */
internal class PieceBuilder(private val targetSeconds: Double, private val shortPieces: Int) {
  private var spans = ArrayList<SpokenSpan>()
  private var built = 0

  /** Returns the piece that is complete now, if any. */
  fun add(span: SpokenSpan): List<AudioPiece> {
    val out = ArrayList<AudioPiece>(2)
    if (spans.isNotEmpty() && spans.last().choice != span.choice) take()?.let { out.add(it) }
    spans.add(span)
    val seconds = (span.audio.endSample - spans.first().audio.startSample) / 16_000.0
    val target = if (built < shortPieces) minOf(targetSeconds, MIN_SECONDS) else targetSeconds
    if (seconds >= target && (span.audio.endsInPause || seconds >= target * 2)) take()?.let { out.add(it) }
    return out
  }

  fun take(): AudioPiece? {
    if (spans.isEmpty()) return null
    built++
    return AudioPiece(spans).also { spans = ArrayList() }
  }

  companion object {
    const val MIN_SECONDS = 30.0
    private const val MAX_SECONDS = 90.0

    /** [totalSeconds] is negative when the file does not say how long it is. */
    fun targetSeconds(totalSeconds: Double, workers: Int): Double =
      if (totalSeconds <= 0.0) MAX_SECONDS else (totalSeconds / (workers * 3)).coerceIn(MIN_SECONDS, MAX_SECONDS)
  }
}
