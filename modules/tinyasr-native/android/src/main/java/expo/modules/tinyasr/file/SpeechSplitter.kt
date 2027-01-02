package expo.modules.tinyasr.file

import kotlin.math.sqrt

/** A stretch of a recording. [endsInPause] is false where nobody paused and it had to be cut anyway. */
internal class AudioSpan(val startSample: Long, val pcm: FloatArray, val endsInPause: Boolean) {
  val endSample: Long get() = startSample + pcm.size
}

/**
 * Cuts a recording at its pauses, so each stretch is usually one sentence in one language.
 *
 * Cutting every few seconds instead goes through the middle of sentences, and mixes two languages in
 * one stretch. Nothing is left out: the spans together are the whole recording.
 *
 * When [isSpeechFrame] is supplied (e.g. from Silero VAD), pause detection uses neural speech
 * activity instead of raw RMS so background music or steady traffic does not prevent sentence cuts.
 */
internal class SpeechSplitter(
  private val isSpeechFrame: ((FloatArray) -> Boolean)? = null
) {
  private var frames = ArrayList<FloatArray>()
  private var levels = ArrayList<Float>()
  private var partial = FloatArray(0)
  private val recentLevels = ArrayDeque<Float>()
  private var quietFrames = 0
  private var nextStart = 0L

  fun push(pcm: FloatArray): List<AudioSpan> {
    val audio = if (partial.isEmpty()) pcm else partial + pcm
    val out = ArrayList<AudioSpan>()
    var at = 0
    while (audio.size - at >= FRAME) {
      addFrame(audio.copyOfRange(at, at + FRAME))?.let { out.add(it) }
      at += FRAME
    }
    partial = audio.copyOfRange(at, audio.size)
    return out
  }

  /** The rest of the recording. */
  fun finish(): AudioSpan? {
    if (partial.isNotEmpty()) {
      frames.add(partial)
      levels.add(0f)
      partial = FloatArray(0)
    }
    return if (frames.isEmpty()) null else take(frames.size, endsInPause = true)
  }

  private fun addFrame(frame: FloatArray): AudioSpan? {
    val level = levelOf(frame)
    frames.add(frame)
    levels.add(level)
    recentLevels.addLast(level)
    if (recentLevels.size > LEVELS_KEPT) recentLevels.removeFirst()
    // Relative to the speaker's own level, so quiet recordings work too.
    val speaking = isSpeechFrame?.invoke(frame)
      ?: (level > maxOf(MIN_LEVEL, LOUD_SHARE * recentLevels.max()))
    quietFrames = if (speaking) 0 else quietFrames + 1

    if (quietFrames >= PAUSE_FRAMES && frames.size >= MIN_FRAMES) {
      return take(frames.size - quietFrames / 2, endsInPause = true)
    }
    if (frames.size >= MAX_FRAMES) {
      val quietest = (frames.size - SEARCH_FRAMES until frames.size - 1).minBy { levels[it] + levels[it + 1] }
      return take(quietest + 1, endsInPause = false)
    }
    return null
  }

  private fun take(count: Int, endsInPause: Boolean): AudioSpan {
    val pcm = FloatArray((0 until count).sumOf { frames[it].size })
    var at = 0
    for (i in 0 until count) {
      frames[i].copyInto(pcm, at)
      at += frames[i].size
    }
    val span = AudioSpan(nextStart, pcm, endsInPause)
    nextStart = span.endSample
    frames = ArrayList(frames.subList(count, frames.size))
    levels = ArrayList(levels.subList(count, levels.size))
    quietFrames = 0
    return span
  }

  private fun levelOf(frame: FloatArray): Float {
    var sum = 0.0
    for (s in frame) sum += (s * s).toDouble()
    return sqrt(sum / frame.size).toFloat()
  }

  internal companion object {
    // Frames are 100 ms. Values were tuned on mixed English and Hindi recordings.
    const val FRAME = 1_600
    const val PAUSE_FRAMES = 4
    const val MIN_FRAMES = 10
    const val MAX_FRAMES = 80
    const val SEARCH_FRAMES = 30
    const val LEVELS_KEPT = 41
    const val MIN_LEVEL = 0.002f
    const val LOUD_SHARE = 0.15f

    /**
     * Splits a long span in two at its quietest internal frame within the middle 50%,
     * preserving every sample so mid-sentence language switches inside a continuous stretch can
     * be recognized in their respective languages.
     */
    fun splitAtQuietest(span: AudioSpan): Pair<AudioSpan, AudioSpan>? {
      val frameCount = span.pcm.size / FRAME
      if (frameCount < 16) return null
      val startFrame = frameCount / 4
      val endFrame = (frameCount * 3) / 4
      var bestFrame = frameCount / 2
      var bestEnergy = Double.MAX_VALUE
      for (f in startFrame until endFrame) {
        val off = f * FRAME
        var sum = 0.0
        for (i in off until off + FRAME) {
          val s = span.pcm[i].toDouble()
          sum += s * s
        }
        if (sum < bestEnergy) {
          bestEnergy = sum
          bestFrame = f
        }
      }
      val cutSample = bestFrame * FRAME
      val first = AudioSpan(span.startSample, span.pcm.copyOfRange(0, cutSample), endsInPause = false)
      val second = AudioSpan(span.startSample + cutSample, span.pcm.copyOfRange(cutSample, span.pcm.size), span.endsInPause)
      return first to second
    }
  }
}
