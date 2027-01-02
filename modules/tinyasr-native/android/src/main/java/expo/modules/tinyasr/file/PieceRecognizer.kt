package expo.modules.tinyasr.file

import expo.modules.tinyasr.engine.Hinglish
import expo.modules.tinyasr.engine.TinyAsrNative
import expo.modules.tinyasr.engine.TranscriptAssembler
import org.json.JSONArray

/** A loaded model and the language to use it in. */
internal class LoadedLanguage(val modelPtr: Long, val code: String)

/** [complete] is false when it was stopped before the end. */
internal class RecognizedPiece(
  val piece: AudioPiece,
  val segments: List<FileTranscriptSegment>,
  val complete: Boolean
)

/** Writes down one piece of a recording. Safe to use from several threads at once. */
internal class PieceRecognizer(
  private val beamWidth: Int,
  private val customWords: String,
  private val hinglish: Boolean,
  private val isStopped: () -> Boolean,
  private val onAudioDone: (samples: Int) -> Unit
) {
  private class Result(val segments: List<FileTranscriptSegment>, val wordTimes: List<Double>)

  /** [others]: languages that are loaded too, by [expo.modules.tinyasr.engine.LanguageChoice.code]. */
  fun recognize(piece: AudioPiece, language: LoadedLanguage, others: Map<String, LoadedLanguage>): RecognizedPiece {
    val first = run(piece.spans.map { it.audio }, language) { onAudioDone(it) }
    val segments = ArrayList(first.segments)

    // Now and then a model skips a whole sentence, mostly one in another language. On its own it does not.
    for (span in piece.spans) {
      if (isStopped()) break
      if ((span.speechSamples ?: span.audio.pcm.size) < MIN_SPEECH) continue
      val from = span.audio.startSample / SAMPLE_RATE
      val to = span.audio.endSample / SAMPLE_RATE
      if (first.wordTimes.any { it >= from && it < to }) continue
      var again = run(listOf(span.audio), language).segments
      val other = span.heard?.let { others[it.code] }
      if (again.isEmpty() && other != null) again = run(listOf(span.audio), other).segments
      segments.addAll(again)
    }
    segments.sortBy { it.start }
    return RecognizedPiece(piece, segments, complete = !isStopped())
  }

  private fun run(audio: List<AudioSpan>, language: LoadedLanguage, onDone: (Int) -> Unit = {}): Result {
    val segments = ArrayList<FileTranscriptSegment>()
    val wordTimes = ArrayList<Double>()
    val offset = audio.first().startSample / SAMPLE_RATE
    val file = TinyAsrNative.nativeFileNew(language.modelPtr, language.code, beamWidth)
    check(file != 0L) { "Failed to initialize file transcription for '${language.code}'." }

    fun drain() {
      while (!isStopped()) {
        val words = TranscriptAssembler.parseWordArray(JSONArray(TinyAsrNative.nativeFileNext(file) ?: return))
        var text = TranscriptAssembler.formatWords(words).trim()
        if (hinglish && Hinglish.appliesTo(language.code)) text = Hinglish.romanize(text)
        if (text.isEmpty()) continue
        words.mapTo(wordTimes) { offset + (it.start + it.end) / 2 }
        segments.add(
          FileTranscriptSegment(offset + words.first().start, offset + words.last().end, text, language.code)
        )
      }
    }

    try {
      if (customWords.isNotBlank()) {
        TinyAsrNative.nativeFileSetContext(file, customWords.trim(), null, null, TinyAsrNative.DEFAULT_CONTEXT_SCORE)
      }
      for (span in audio) {
        if (isStopped()) break
        TinyAsrNative.nativeFilePush(file, span.pcm, span.pcm.size)
        drain()
        onDone(span.pcm.size)
      }
      if (!isStopped()) {
        TinyAsrNative.nativeFileFinish(file)
        drain()
      }
    } finally {
      TinyAsrNative.nativeFileFree(file)
    }
    return Result(segments, wordTimes)
  }

  private companion object {
    const val SAMPLE_RATE = 16_000.0
    const val MIN_SPEECH = 9_600
  }
}
