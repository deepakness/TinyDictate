package expo.modules.tinyasr.bubble

import expo.modules.tinyasr.engine.TranscriptDelta
import expo.modules.tinyasr.ime.DictationEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityConnectionTest {
  private class FakeField(var text: String = "") : TextField {
    override fun commit(text: CharSequence) { this.text += text }
    override fun textBeforeCursor(length: Int) = text.takeLast(length)
    override fun deleteBeforeCursor(length: Int) { text = text.dropLast(length) }
  }

  private fun delta(commit: String = "", partial: String = "", replace: String? = null) =
    TranscriptDelta(commit, replace, partial, "", false, 0.0)

  private var field: FakeField? = FakeField("Hi.")
  private val connection = AccessibilityConnection { field }
  private val editor = DictationEditor { connection }

  @Test
  fun onlyWritesWordsThatAreFinal() {
    editor.apply(delta(partial = "how ar"))
    assertEquals("Hi.", field?.text)
    editor.apply(delta(commit = "How are you?", partial = " I am"))
    assertEquals("Hi. How are you?", field?.text)
    editor.apply(delta(commit = " I am fine."))
    assertEquals("Hi. How are you? I am fine.", field?.text)
  }

  @Test
  fun keepsUnfinishedWordsWhenItStops() {
    editor.apply(delta(partial = "how are"))
    editor.finish()
    assertEquals("Hi. how are", field?.text)
  }

  @Test
  fun rewritesAndCancels() {
    editor.apply(delta(commit = "How are"))
    editor.apply(delta(replace = "How are you?"))
    assertEquals("Hi. How are you?", field?.text)
    editor.apply(delta(partial = " and"))
    assertTrue(editor.undo())
    assertEquals("Hi.", field?.text)
  }

  @Test
  fun doesNotDeleteWhatThePersonTyped() {
    editor.apply(delta(commit = "How are you?"))
    field?.text += "x"
    assertFalse(editor.undo())
    assertEquals("Hi. How are you?x", field?.text)
  }

  @Test
  fun survivesAFieldThatIsGone() {
    editor.apply(delta(partial = "how"))
    field = null
    editor.apply(delta(commit = "How"))
    editor.finish()
    assertFalse(editor.undo())
  }
}
