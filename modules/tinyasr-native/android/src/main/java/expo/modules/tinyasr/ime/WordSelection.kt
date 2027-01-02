package expo.modules.tinyasr.ime

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import java.text.BreakIterator

private val SEPARATOR = Regex("[\\p{P}\\p{Z}\\s]+")
private const val MAX_SWIPE_CHARS = 1_000

/**
 * Snapshots the focused field once when a backspace swipe-delete gesture begins, avoiding repeated
 * Binder IPC reads on every move step and guarding against editors (e.g. WebViews) that return
 * `null` from [InputConnection.getExtractedText] or out-of-range selection bounds.
 */
internal class WordSwipeSession private constructor(
  private val before: String,
  private val cursor: Int,
  private val initialSelectionStart: Int,
  private val initialSelectionEnd: Int
) {
  /**
   * Selects the last [count] words before the snapshotted cursor.
   * Returns `true` when at least one character is actively selected for deletion on lift.
   */
  fun select(ic: InputConnection, count: Int): Boolean {
    if (count <= 0) {
      ic.setSelection(initialSelectionStart, initialSelectionEnd)
      return false
    }
    val len = lengthOfLastWords(before, count)
    if (len <= 0) {
      ic.setSelection(initialSelectionStart, initialSelectionEnd)
      return false
    }
    ic.setSelection((cursor - len).coerceAtLeast(0), cursor)
    return true
  }

  companion object {
    fun start(ic: InputConnection): WordSwipeSession? {
      val req = ExtractedTextRequest().apply {
        hintMaxChars = MAX_SWIPE_CHARS
        hintMaxLines = 20
      }
      val field = ic.getExtractedText(req, 0) ?: return null
      val text = field.text ?: return null
      val rawEnd = maxOf(field.selectionStart, field.selectionEnd)
      if (rawEnd < 0) return null
      val end = rawEnd.coerceIn(0, text.length)
      val rawStart = minOf(field.selectionStart, field.selectionEnd)
      val start = if (rawStart < 0) end else rawStart.coerceIn(0, end)
      val before = text.subSequence(0, end).takeLast(MAX_SWIPE_CHARS).toString()
      val offset = field.startOffset.coerceAtLeast(0)
      return WordSwipeSession(
        before = before,
        cursor = offset + end,
        initialSelectionStart = offset + start,
        initialSelectionEnd = offset + end
      )
    }
  }
}

/** Selects the last [count] words before the cursor, or before the end of the current selection. */
internal fun InputConnection.selectLastWords(count: Int): Boolean =
  WordSwipeSession.start(this)?.select(this, count) == true

/** Includes the spaces and punctuation after each word. */
internal fun lengthOfLastWords(text: String, count: Int): Int {
  if (count <= 0 || text.isEmpty()) return 0
  val words = BreakIterator.getWordInstance().apply { setText(text) }
  var end = words.last()
  repeat(count) {
    do {
      val start = words.previous()
      if (start == BreakIterator.DONE) return text.length
      val word = text.substring(start, end)
      end = start
    } while (SEPARATOR.matches(word))
  }
  return text.length - end
}
