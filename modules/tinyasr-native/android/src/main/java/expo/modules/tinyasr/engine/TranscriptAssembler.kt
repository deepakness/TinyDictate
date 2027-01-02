package expo.modules.tinyasr.engine

import org.json.JSONArray
import org.json.JSONObject

data class AsrWord(
  val text: String,
  val start: Double,
  val end: Double,
  val join: Boolean
)

sealed class AsrEvent {
  data class Commit(val words: List<AsrWord>) : AsrEvent()
  data class Replace(val words: List<AsrWord>) : AsrEvent()
  data class Partial(val open: List<AsrWord>, val tail: List<AsrWord>) : AsrEvent()
  data class Eou(val at: Double, val probability: Double) : AsrEvent()
}

data class TranscriptDelta(
  val newlyCommittedText: String,
  val replacedAllCommittedText: String?,
  val currentPartialText: String,
  val fullText: String,
  val endOfTurnDetected: Boolean,
  val endOfTurnProbability: Double
)

/**
 * Pure Kotlin parser and text assembler for TinyASR JSON event streams.
 *
 * Follows TinyASR's spacing rules:
 * - Words are separated by a single space unless `join == true` (CJK, Khmer, punctuation/newlines).
 * - `\n` and `\n\n` tokens from `tinypar` never get extra spaces before or after them.
 */
class TranscriptAssembler {
  /** Committed words from earlier sessions before a mid-dictation language switch; never cleared by `replace`. */
  private val frozenCommittedWords = mutableListOf<AsrWord>()
  private val committedWords = mutableListOf<AsrWord>()
  private var openWords: List<AsrWord> = emptyList()
  private var tailWords: List<AsrWord> = emptyList()

  /** Where the current session began; its own word times count from zero. */
  private var sessionStart = 0.0

  /** Normalized text of the last frozen word right before a switch, to avoid boundary duplicates. */
  private var boundaryDedupWord: String? = null

  /** The new session's first words are final, so only a full rewrite can bring the duplicate back. */
  private var boundaryCommitted = false

  /** Writes the words of the current session in Latin letters. Words of earlier sessions stay as they are. */
  var hinglish = false

  fun reset() {
    hinglish = false
    frozenCommittedWords.clear()
    committedWords.clear()
    openWords = emptyList()
    tailWords = emptyList()
    sessionStart = 0.0
    boundaryDedupWord = null
    boundaryCommitted = false
  }

  /** End timestamp in seconds of the latest recognized word, or -1.0 if none yet. */
  fun lastWordEndSeconds(): Double =
    (tailWords.lastOrNull() ?: openWords.lastOrNull() ?: lastCommittedWord())?.end ?: -1.0

  /**
   * Continues in a new recognizer session that starts [atSeconds] into the dictation: words from
   * there on are dropped, because the new session hears that audio again, and the rest is frozen so
   * later `replace` events never touch it. The returned delta makes the text field match.
   */
  fun continueFrom(atSeconds: Double): TranscriptDelta {
    val limit = atSeconds - CUT_TOLERANCE_SECONDS
    val keptCommitted = committedWords.takeWhile { it.start < limit }
    val committedCut = keptCommitted.size < committedWords.size
    val keptOpen = if (committedCut) emptyList() else (openWords + tailWords).takeWhile { it.start < limit }

    val before = formatWords(allCommittedWords())
    frozenCommittedWords.addAll(keptCommitted)
    frozenCommittedWords.addAll(keptOpen)
    committedWords.clear()
    openWords = emptyList()
    tailWords = emptyList()
    sessionStart = atSeconds
    boundaryDedupWord = frozenCommittedWords.lastOrNull()?.text?.let(::normalizeBoundaryWord)
      ?.takeIf { it.length >= 2 }
    boundaryCommitted = false

    val after = getFullText()
    return TranscriptDelta(
      newlyCommittedText = if (committedCut) "" else after.removePrefix(before),
      replacedAllCommittedText = if (committedCut) after else null,
      currentPartialText = "",
      fullText = after,
      endOfTurnDetected = false,
      endOfTurnProbability = 0.0
    )
  }

  private fun inHinglish(event: AsrEvent): AsrEvent {
    fun write(words: List<AsrWord>) = words.map { it.copy(text = Hinglish.romanize(it.text)) }
    return when (event) {
      is AsrEvent.Commit -> AsrEvent.Commit(write(event.words))
      is AsrEvent.Replace -> AsrEvent.Replace(write(event.words))
      is AsrEvent.Partial -> AsrEvent.Partial(write(event.open), write(event.tail))
      is AsrEvent.Eou -> event
    }
  }

  private fun shifted(words: List<AsrWord>): List<AsrWord> =
    if (sessionStart == 0.0) words
    else words.map { it.copy(start = it.start + sessionStart, end = it.end + sessionStart) }

  private fun allCommittedWords(): List<AsrWord> {
    if (frozenCommittedWords.isEmpty()) return committedWords
    if (committedWords.isEmpty()) return frozenCommittedWords
    val merged = ArrayList<AsrWord>(frozenCommittedWords.size + committedWords.size)
    merged.addAll(frozenCommittedWords)
    merged.addAll(committedWords)
    return merged
  }

  private fun lastCommittedWord(): AsrWord? =
    committedWords.lastOrNull() ?: frozenCommittedWords.lastOrNull()

  private fun hasCommittedWords(): Boolean =
    committedWords.isNotEmpty() || frozenCommittedWords.isNotEmpty()

  /** Drops a single duplicated word immediately across a mid-dictation language-switch boundary. */
  private fun dedupBoundaryLeading(words: List<AsrWord>): List<AsrWord> {
    val target = boundaryDedupWord ?: return words
    if (words.isEmpty()) return words
    val firstNorm = normalizeBoundaryWord(words.first().text)
    return if (firstNorm == target) words.drop(1) else words
  }

  private fun normalizeBoundaryWord(text: String): String =
    text.lowercase().filter {
      // Vowel signs are marks, not letters: without them "मेरी" and "मेरा" would be the same word.
      it.isLetterOrDigit() || it.category in COMBINING_MARKS
    }

  /** Updates a live composing partial from an external recognizer (e.g. Sherpa simulated streaming). */
  fun setExternalPartialText(rawText: String): TranscriptDelta {
    val trimmed = rawText.trim()
    openWords = if (trimmed.isEmpty()) emptyList() else listOf(AsrWord(trimmed, 0.0, 0.0, join = false))
    tailWords = emptyList()
    val partialStr = if (trimmed.isEmpty()) {
      ""
    } else {
      val needsLeadingSpace =
        hasCommittedWords() && lastCommittedWord()?.text?.endsWith("\n") != true
      (if (needsLeadingSpace) " " else "") + trimmed
    }
    return TranscriptDelta(
      newlyCommittedText = "",
      replacedAllCommittedText = null,
      currentPartialText = partialStr,
      fullText = getFullText(),
      endOfTurnDetected = false,
      endOfTurnProbability = 0.0
    )
  }

  /** Appends an external committed utterance (e.g. from Sherpa-ONNX) with proper spacing. */
  fun appendExternalText(rawText: String): TranscriptDelta {
    val trimmed = rawText.trim()
    if (trimmed.isEmpty()) {
      return TranscriptDelta(
        newlyCommittedText = "",
        replacedAllCommittedText = null,
        currentPartialText = "",
        fullText = getFullText(),
        endOfTurnDetected = false,
        endOfTurnProbability = 0.0
      )
    }
    val hadPrior = hasCommittedWords()
    val prevEndsWithNewline = lastCommittedWord()?.text?.endsWith("\n") == true
    val prefix = if (hadPrior && !prevEndsWithNewline) " " else ""
    committedWords.add(AsrWord(trimmed, 0.0, 0.0, join = false))
    openWords = emptyList()
    tailWords = emptyList()
    return TranscriptDelta(
      newlyCommittedText = prefix + trimmed,
      replacedAllCommittedText = null,
      currentPartialText = "",
      fullText = getFullText(),
      endOfTurnDetected = true,
      endOfTurnProbability = 1.0
    )
  }

  fun wordCount(): Int = frozenCommittedWords.size + committedWords.size + openWords.size + tailWords.size

  fun hasAnyWords(): Boolean =
    hasCommittedWords() || openWords.isNotEmpty() || tailWords.isNotEmpty()

  fun getCommittedText(): String = formatWords(allCommittedWords())

  fun getPartialText(): String {
    val combined = openWords + tailWords
    if (combined.isEmpty()) return ""
    return formatWords(combined)
  }

  fun getFullText(): String {
    val committed = allCommittedWords()
    val all = ArrayList<AsrWord>(committed.size + openWords.size + tailWords.size)
    all.addAll(committed)
    all.addAll(openWords)
    all.addAll(tailWords)
    return formatWords(all)
  }

  /** [finished]: these are the last events of the session, so words that are missing now never come back. */
  fun applyEventsJson(json: String, finished: Boolean = false): TranscriptDelta {
    val events = parseEvents(json).let { if (hinglish) it.map(::inHinglish) else it }
    val onScreen = openWords + tailWords
    val committedBefore = committedWords.size
    var newlyCommitted = StringBuilder()
    var replacedAll: String? = null
    var eouDetected = false
    var eouProb = 0.0

    for (event in events) {
      when (event) {
        is AsrEvent.Commit -> {
          val words = if (boundaryCommitted) event.words else dedupBoundaryLeading(event.words)
          if (event.words.isNotEmpty()) boundaryCommitted = true
          if (words.isNotEmpty()) {
            val hadPrior = hasCommittedWords()
            val prevEndsWithNewline = lastCommittedWord()?.text?.endsWith("\n") == true
            val firstWord = words.first()
            val chunkText = formatWords(words)
            if (hadPrior && !prevEndsWithNewline && !firstWord.join && !isNewlineToken(firstWord.text)) {
              newlyCommitted.append(' ')
            }
            newlyCommitted.append(chunkText)
            committedWords.addAll(shifted(words))
          }
          openWords = emptyList()
          tailWords = emptyList()
        }

        is AsrEvent.Replace -> {
          // Repeats the whole session from its first word, so the duplicate is in here again.
          val words = dedupBoundaryLeading(event.words)
          if (event.words.isNotEmpty()) boundaryCommitted = true
          committedWords.clear()
          committedWords.addAll(shifted(words))
          openWords = emptyList()
          tailWords = emptyList()
          replacedAll = formatWords(allCommittedWords())
          newlyCommitted = StringBuilder()
        }

        is AsrEvent.Partial -> {
          val dedupOpen = if (boundaryCommitted) event.open else dedupBoundaryLeading(event.open)
          val dedupTail =
            if (boundaryCommitted || event.open.isNotEmpty()) event.tail else dedupBoundaryLeading(event.tail)
          openWords = shifted(dedupOpen)
          tailWords = shifted(dedupTail)
        }

        is AsrEvent.Eou -> {
          eouProb = event.probability
          if (event.probability > 0.5) {
            eouDetected = true
          }
        }
      }
    }

    // At the end of a sentence TinyASR listens to it once more, and sometimes writes little or nothing
    // the second time. Words that someone has already seen must not disappear.
    val settled = openWords.isEmpty() && tailWords.isEmpty() &&
      (finished || events.any { it is AsrEvent.Commit && it.words.isNotEmpty() })
    if (settled && onScreen.size >= MIN_WORDS_TO_KEEP) {
      val rewritten = replacedAll != null
      val written = if (rewritten) {
        events.sumOf { if (it is AsrEvent.Commit) it.words.size else 0 }
      } else {
        committedWords.size - committedBefore
      }
      if (rewritten && written == 0) {
        committedWords.addAll(onScreen)
        replacedAll = formatWords(allCommittedWords())
      } else if (!rewritten && written * 2 < onScreen.size) {
        while (committedWords.size > committedBefore) committedWords.removeAt(committedWords.lastIndex)
        val space = hasCommittedWords() && lastCommittedWord()?.text?.endsWith("\n") != true &&
          !onScreen.first().join && !isNewlineToken(onScreen.first().text)
        newlyCommitted = StringBuilder(if (space) " " else "").append(formatWords(onScreen))
        committedWords.addAll(onScreen)
      }
    }

    val partialCombined = openWords + tailWords
    val partialStr = if (partialCombined.isEmpty()) {
      ""
    } else {
      val needsLeadingSpace =
        hasCommittedWords() &&
          lastCommittedWord()?.text?.endsWith("\n") != true &&
          !partialCombined.first().join &&
          !isNewlineToken(partialCombined.first().text)
      (if (needsLeadingSpace) " " else "") + formatWords(partialCombined)
    }

    return TranscriptDelta(
      newlyCommittedText = newlyCommitted.toString(),
      replacedAllCommittedText = replacedAll,
      currentPartialText = partialStr,
      fullText = getFullText(),
      endOfTurnDetected = eouDetected,
      endOfTurnProbability = eouProb
    )
  }

  companion object {
    private const val CUT_TOLERANCE_SECONDS = 0.05

    /** Fewer may be a noise that was taken for speech. */
    private const val MIN_WORDS_TO_KEEP = 4
    private val COMBINING_MARKS =
      setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)

    fun isNewlineToken(text: String): Boolean = text == "\n" || text == "\n\n"

    fun parseWordArray(arr: JSONArray?): List<AsrWord> {
      if (arr == null || arr.length() == 0) return emptyList()
      val out = ArrayList<AsrWord>(arr.length())
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        out.add(
          AsrWord(
            text = obj.optString("text", ""),
            start = obj.optDouble("start", 0.0),
            end = obj.optDouble("end", 0.0),
            join = obj.optBoolean("join", false)
          )
        )
      }
      return out
    }

    fun parseEvents(json: String): List<AsrEvent> {
      val trimmed = json.trim()
      if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
      val arr = JSONArray(trimmed)
      val out = ArrayList<AsrEvent>(arr.length())
      for (i in 0 until arr.length()) {
        val obj: JSONObject = arr.optJSONObject(i) ?: continue
        when (obj.optString("type", "")) {
          "commit" -> out.add(AsrEvent.Commit(parseWordArray(obj.optJSONArray("words"))))
          "replace" -> out.add(AsrEvent.Replace(parseWordArray(obj.optJSONArray("words"))))
          "partial" -> out.add(
            AsrEvent.Partial(
              open = parseWordArray(obj.optJSONArray("open")),
              tail = parseWordArray(obj.optJSONArray("tail"))
            )
          )
          "eou" -> out.add(
            AsrEvent.Eou(
              at = obj.optDouble("at", 0.0),
              probability = obj.optDouble("p", 0.0)
            )
          )
        }
      }
      return out
    }

    fun formatWords(words: List<AsrWord>): String {
      if (words.isEmpty()) return ""
      val sb = StringBuilder()
      for (i in words.indices) {
        val w = words[i]
        if (w.text.isEmpty()) continue
        if (isNewlineToken(w.text)) {
          sb.append(w.text)
          continue
        }
        val prevEndsWithNewline = sb.isNotEmpty() && sb[sb.length - 1] == '\n'
        if (sb.isNotEmpty() && !prevEndsWithNewline && !w.join) {
          sb.append(' ')
        }
        sb.append(w.text)
      }
      return sb.toString()
    }

    fun formatFilePiecesJson(piecesJson: String): String {
      val trimmed = piecesJson.trim()
      if (trimmed.isEmpty() || trimmed == "[]") return ""
      val outer = JSONArray(trimmed)
      val allWords = mutableListOf<AsrWord>()
      for (i in 0 until outer.length()) {
        val piece = outer.optJSONArray(i) ?: continue
        allWords.addAll(parseWordArray(piece))
      }
      return formatWords(allWords)
    }

    /**
     * Determines whether a leading space should be prepended before inserting `text`
     * into an editor whose character immediately before the cursor is `charBeforeCursor`.
     */
    fun needsLeadingSpace(charBeforeCursor: Char?, textToInsert: String): Boolean {
      if (charBeforeCursor == null || textToInsert.isEmpty()) return false
      if (charBeforeCursor.isWhitespace()) return false
      if (charBeforeCursor in charArrayOf('(', '[', '{', '"', '\'', '“', '‘', '/', '-')) return false
      val first = textToInsert.first()
      if (first.isWhitespace()) return false
      if (first in charArrayOf('.', ',', '!', '?', ';', ':', ')', ']', '}', '。', '，', '！', '？', '\n')) {
        return false
      }
      return true
    }
  }
}
