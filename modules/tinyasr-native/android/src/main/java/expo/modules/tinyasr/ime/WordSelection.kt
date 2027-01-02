package expo.modules.tinyasr.ime

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import java.text.BreakIterator

private val SEPARATOR = Regex("[\\p{P}\\p{Z}\\s]+")

/** Selects the last [count] words before the cursor, or before the end of the current selection. */
internal fun InputConnection.selectLastWords(count: Int) {
  val field = getExtractedText(ExtractedTextRequest(), 0) ?: return
  val end = maxOf(field.selectionStart, field.selectionEnd)
  if (end < 0) return
  val before = field.text?.take(end)?.takeLast(1_000)?.toString() ?: return
  val cursor = field.startOffset + end
  setSelection(cursor - lengthOfLastWords(before, count), cursor)
}

/** Includes the spaces and punctuation after each word. */
internal fun lengthOfLastWords(text: String, count: Int): Int {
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
