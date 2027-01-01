package expo.modules.tinyasr.ime

import android.view.inputmethod.InputConnection
import expo.modules.tinyasr.engine.TranscriptDelta
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationEditorTest {
  /** Minimal text field: the cursor sits at the end of `text + composing`. */
  private class FakeField(var text: String = "") {
    var composing = ""
    val content get() = text + composing

    val connection = Proxy.newProxyInstance(
      InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)
    ) { _, method, args ->
      when (method.name) {
        "commitText" -> { text += args[0]; composing = "" }
        "setComposingText" -> composing = args[0].toString()
        "finishComposingText" -> { text += composing; composing = "" }
        "deleteSurroundingText" -> text = text.dropLast(args[0] as Int)
        "getTextBeforeCursor" -> return@newProxyInstance content.takeLast(args[0] as Int)
      }
      true
    } as InputConnection
  }

  private fun partial(text: String) = delta(partial = text)
  private fun delta(commit: String = "", partial: String = "", replace: String? = null) =
    TranscriptDelta(commit, replace, partial, "", false, 0.0)

  @Test
  fun startsWithoutLeadingSpaceInAnEmptyField() {
    val field = FakeField()
    val editor = DictationEditor { field.connection }
    editor.apply(partial("hel"))
    editor.apply(partial("hello"))
    editor.apply(delta(commit = "Hello", partial = " world"))
    editor.apply(delta(commit = " world."))
    assertEquals("Hello world.", field.content)
  }

  @Test
  fun separatesDictationFromExistingText() {
    val field = FakeField("Hi.")
    val editor = DictationEditor { field.connection }
    editor.apply(partial("how are"))
    editor.apply(delta(commit = "How are you?"))
    assertEquals("Hi. How are you?", field.content)
  }

  @Test
  fun undoRestoresTheFieldExactly() {
    val field = FakeField("Hi.")
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "How are you?"))
    editor.finish()
    assertTrue(editor.canUndo)
    assertTrue(editor.undo())
    assertEquals("Hi.", field.content)
    assertFalse(editor.canUndo)
  }

  @Test
  fun undoNeverTouchesTextItDidNotWrite() {
    val field = FakeField()
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "Hello"))
    field.text += " and more"
    assertFalse(editor.undo())
    assertEquals("Hello and more", field.content)
  }

  @Test
  fun paragraphRewriteReplacesOnlyTheDictation() {
    val field = FakeField("Notes:")
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "One. Two."))
    editor.apply(delta(replace = "One.\n\nTwo."))
    assertEquals("Notes: One.\n\nTwo.", field.content)
    assertTrue(editor.undo())
    assertEquals("Notes:", field.content)
  }

  @Test
  fun paragraphRewriteIsSkippedAfterManualEdits() {
    val field = FakeField()
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "One. Two."))
    field.text = "One. Three."
    editor.apply(delta(replace = "One.\n\nTwo."))
    assertEquals("One. Three.", field.content)
  }

  @Test
  fun finishKeepsWordsStillBeingRefined() {
    val field = FakeField()
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "Hello", partial = " wor"))
    editor.finish()
    assertEquals("Hello wor", field.text)
    assertTrue(editor.undo())
    assertEquals("", field.content)
  }

  @Test
  fun languageSwitchCanRemoveEverythingWrittenSoFar() {
    val field = FakeField("Hi.")
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "Cull"))
    editor.apply(delta(replace = ""))
    assertEquals("Hi.", field.content)
    editor.apply(delta(commit = "कल"))
    assertEquals("Hi. कल", field.content)
  }

  @Test
  fun replaceLastDictationSwapsTextAtomicallyAndRespectsManualEdits() {
    val field = FakeField("Hi.")
    val editor = DictationEditor { field.connection }
    editor.apply(delta(commit = "Wrong text"))
    editor.finish()
    assertTrue(editor.replaceLastDictation("सही शब्द"))
    assertEquals("Hi. सही शब्द", field.content)
    assertTrue(editor.canUndo)

    // Manual edit prevents destructive replacement
    field.text += "!"
    assertFalse(editor.replaceLastDictation("Other"))
    assertEquals("Hi. सही शब्द!", field.content)
  }
}
