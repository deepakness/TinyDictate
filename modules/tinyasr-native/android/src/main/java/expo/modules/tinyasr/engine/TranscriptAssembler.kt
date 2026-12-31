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
  private val committedWords = mutableListOf<AsrWord>()
  private var openWords: List<AsrWord> = emptyList()
  private var tailWords: List<AsrWord> = emptyList()

  fun reset() {
    committedWords.clear()
    openWords = emptyList()
    tailWords = emptyList()
  }

  /**
   * Preserves all previously committed sentences while dropping uncommitted partial words
   * (used when mid-dictation auto-detect switches languages on a new sentence after a pause).
   */
  fun clearPendingPartials() {
    openWords = emptyList()
    tailWords = emptyList()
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
    val hadPrior = committedWords.isNotEmpty()
    val prevEndsWithNewline = committedWords.lastOrNull()?.text?.endsWith("\n") == true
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

  fun hasAnyWords(): Boolean =
    committedWords.isNotEmpty() || openWords.isNotEmpty() || tailWords.isNotEmpty()

  fun getCommittedText(): String = formatWords(committedWords)

  fun getPartialText(): String {
    val combined = openWords + tailWords
    if (combined.isEmpty()) return ""
    return formatWords(combined)
  }

  fun getFullText(): String {
    val all = ArrayList<AsrWord>(committedWords.size + openWords.size + tailWords.size)
    all.addAll(committedWords)
    all.addAll(openWords)
    all.addAll(tailWords)
    return formatWords(all)
  }

  fun applyEventsJson(json: String): TranscriptDelta {
    val events = parseEvents(json)
    var newlyCommitted = StringBuilder()
    var replacedAll: String? = null
    var eouDetected = false
    var eouProb = 0.0

    for (event in events) {
      when (event) {
        is AsrEvent.Commit -> {
          if (event.words.isNotEmpty()) {
            val hadPrior = committedWords.isNotEmpty()
            val prevEndsWithNewline = committedWords.lastOrNull()?.text?.endsWith("\n") == true
            val firstWord = event.words.first()
            val chunkText = formatWords(event.words)
            if (hadPrior && !prevEndsWithNewline && !firstWord.join && !isNewlineToken(firstWord.text)) {
              newlyCommitted.append(' ')
            }
            newlyCommitted.append(chunkText)
            committedWords.addAll(event.words)
          }
          openWords = emptyList()
          tailWords = emptyList()
        }

        is AsrEvent.Replace -> {
          committedWords.clear()
          committedWords.addAll(event.words)
          openWords = emptyList()
          tailWords = emptyList()
          replacedAll = formatWords(committedWords)
          newlyCommitted = StringBuilder()
        }

        is AsrEvent.Partial -> {
          openWords = event.open
          tailWords = event.tail
        }

        is AsrEvent.Eou -> {
          eouProb = event.probability
          if (event.probability > 0.5) {
            eouDetected = true
          }
        }
      }
    }

    val partialCombined = openWords + tailWords
    val partialStr = if (partialCombined.isEmpty()) {
      ""
    } else {
      val needsLeadingSpace =
        committedWords.isNotEmpty() &&
          committedWords.lastOrNull()?.text?.endsWith("\n") != true &&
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
