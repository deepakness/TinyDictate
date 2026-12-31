package expo.modules.tinyasr.engine

/**
 * Notices when someone starts and pauses speaking, before the language is known.
 *
 * A fixed loudness limit loses the first words of anyone who speaks softly or holds the phone away,
 * so loudness only decides when it is worth asking the speech detector.
 */
internal class SpeechGate(private val speechSamples: (FloatArray) -> Int) {
  private val levels = ArrayDeque<Float>()
  private var sinceCheck = 0

  /** Whether a chunk with this [level] is loud compared with the last few seconds. */
  fun isLoud(level: Float): Boolean {
    levels.addLast(level)
    if (levels.size > LEVELS_KEPT) levels.removeFirst()
    return level > maxOf(MIN_LEVEL, LOUD_SHARE * levels.max())
  }

  /** Call for each new chunk until it returns true. [recent] ends with that chunk. */
  fun hasStarted(recent: List<FloatArray>, level: Float): Boolean {
    isLoud(level)
    if (++sinceCheck < CHECK_EVERY_CHUNKS || levels.takeLast(WINDOW_CHUNKS).none { it > MIN_LEVEL }) return false
    sinceCheck = 0
    val chunks = recent.takeLast(WINDOW_CHUNKS)
    val window = FloatArray(chunks.sumOf { it.size })
    var at = 0
    for (c in chunks) {
      c.copyInto(window, at)
      at += c.size
    }
    val speech = speechSamples(window)
    return if (speech < 0) level > LEVEL_WITHOUT_DETECTOR else speech >= MIN_SPEECH
  }

  internal companion object {
    /** Audio kept from before speech was noticed (2 s), so its first words are never lost. */
    const val PREROLL_CHUNKS = 20

    /** Just above the noise of a phone microphone in a quiet room. */
    const val MIN_LEVEL = 0.002f
    const val LOUD_SHARE = 0.15f
    private const val LEVELS_KEPT = 40
    private const val WINDOW_CHUNKS = 10
    private const val CHECK_EVERY_CHUNKS = 2
    private const val MIN_SPEECH = 2_400
    private const val LEVEL_WITHOUT_DETECTOR = 0.020f
  }
}
