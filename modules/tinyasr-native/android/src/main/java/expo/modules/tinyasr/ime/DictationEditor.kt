package expo.modules.tinyasr.ime

import android.view.inputmethod.InputConnection
import expo.modules.tinyasr.engine.TranscriptAssembler
import expo.modules.tinyasr.engine.TranscriptDelta

/**
 * Writes one dictation into the focused text field and remembers exactly what it inserted.
 *
 * Every destructive edit (undo, cancel, paragraph rewrite) first checks that the text in front of
 * the cursor is still what we put there, so text the user typed or moved is never deleted.
 */
internal class DictationEditor(private val connection: () -> InputConnection?) {
  private val inserted = StringBuilder()
  private var composing = ""
  private var prefix: String? = null

  val canUndo: Boolean
    get() = inserted.isNotEmpty() && composing.isEmpty()

  /** Forgets the previous dictation; nothing in the text field changes. */
  fun reset() {
    inserted.setLength(0)
    composing = ""
    prefix = null
  }

  fun apply(delta: TranscriptDelta) {
    val ic = connection() ?: return
    ic.beginBatchEdit()
    try {
      val rewritten = delta.replacedAllCommittedText
      if (rewritten != null) {
        clearComposing(ic)
        if (inserted.isEmpty() || deleteInserted(ic)) commit(ic, rewritten)
        return
      }
      if (delta.newlyCommittedText.isNotEmpty()) {
        commit(ic, delta.newlyCommittedText)
      }
      if (delta.currentPartialText.isNotEmpty()) {
        val text = leadingSpace(ic, delta.currentPartialText) + delta.currentPartialText
        ic.setComposingText(text, 1)
        composing = text
      } else {
        clearComposing(ic)
      }
    } finally {
      ic.endBatchEdit()
    }
  }

  /** Keeps everything written so far, including words that were still being refined. */
  fun finish() {
    if (composing.isEmpty()) return
    connection()?.finishComposingText()
    inserted.append(composing)
    composing = ""
  }

  /** Removes only the words that are still being refined. */
  fun dropUnconfirmed() {
    connection()?.let { clearComposing(it) }
    composing = ""
  }

  /** Removes the whole dictation. Returns false when the text has changed since. */
  fun undo(): Boolean {
    val ic = connection() ?: return false
    ic.beginBatchEdit()
    try {
      clearComposing(ic)
      return inserted.isEmpty() || deleteInserted(ic)
    } finally {
      ic.endBatchEdit()
      reset()
    }
  }

  private fun commit(ic: InputConnection, text: String) {
    val full = leadingSpace(ic, text) + text
    // Replaces the composing region, if there is one.
    ic.commitText(full, 1)
    composing = ""
    inserted.append(full)
  }

  private fun clearComposing(ic: InputConnection) {
    if (composing.isEmpty()) return
    ic.setComposingText("", 1)
    ic.finishComposingText()
    composing = ""
  }

  private fun deleteInserted(ic: InputConnection): Boolean {
    val before = ic.getTextBeforeCursor(inserted.length, 0)?.toString()
    if (before != inserted.toString()) return false
    ic.deleteSurroundingText(inserted.length, 0)
    inserted.setLength(0)
    return true
  }

  /**
   * Space separating the dictation from existing text. It is decided once, before anything is
   * written: afterwards the character before the cursor is our own.
   */
  private fun leadingSpace(ic: InputConnection, text: String): String {
    if (inserted.isNotEmpty()) return ""
    return prefix ?: run {
      val before = ic.getTextBeforeCursor(1, 0)?.lastOrNull()
      (if (TranscriptAssembler.needsLeadingSpace(before, text)) " " else "").also { prefix = it }
    }
  }
}
