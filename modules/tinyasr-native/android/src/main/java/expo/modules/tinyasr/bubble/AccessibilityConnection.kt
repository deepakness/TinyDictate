package expo.modules.tinyasr.bubble

import android.accessibilityservice.InputMethod
import android.os.Build
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.annotation.RequiresApi

/** The few things an accessibility service can do in a text field. */
internal interface TextField {
  fun commit(text: CharSequence)
  fun textBeforeCursor(length: Int): CharSequence?
  fun deleteBeforeCursor(length: Int)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class AccessibilityTextField(private val connection: InputMethod.AccessibilityInputConnection) : TextField {
  override fun commit(text: CharSequence) = connection.commitText(text, 1, null)

  override fun textBeforeCursor(length: Int): CharSequence? {
    val around = connection.getSurroundingText(length, 0, 0) ?: return null
    val cursor = minOf(around.selectionStart, around.selectionEnd)
    if (cursor < 0) return null
    return around.text.subSequence(0, cursor.coerceAtMost(around.text.length))
  }

  override fun deleteBeforeCursor(length: Int) = connection.deleteSurroundingText(length, 0)
}

/**
 * Lets [expo.modules.tinyasr.ime.DictationEditor] write through the accessibility service.
 *
 * There is no composing text here, which is text that is still changing. Such words are kept until
 * they are final, and the floating button shows them instead.
 */
internal class AccessibilityConnection(
  private val field: () -> TextField?
) : InputConnectionWrapper(null, true) {
  private var unfinished: CharSequence = ""

  /** The unfinished words belong to one dictation. */
  fun reset() {
    unfinished = ""
  }

  override fun beginBatchEdit(): Boolean = true

  override fun endBatchEdit(): Boolean = false

  override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
    unfinished = text ?: ""
    return true
  }

  override fun finishComposingText(): Boolean {
    val text = unfinished
    unfinished = ""
    return text.isEmpty() || commitText(text, 1)
  }

  override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
    unfinished = ""
    val target = field() ?: return false
    if (!text.isNullOrEmpty()) target.commit(text)
    return true
  }

  override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? = field()?.textBeforeCursor(n)

  override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
    val target = field() ?: return false
    target.deleteBeforeCursor(beforeLength)
    return true
  }

  /** The wrapper forwards everything else to a connection that does not exist. */
  override fun setTarget(target: InputConnection?) = Unit
}
