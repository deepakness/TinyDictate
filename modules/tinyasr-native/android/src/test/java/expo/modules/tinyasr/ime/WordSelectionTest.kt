package expo.modules.tinyasr.ime

import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordSelectionTest {
  private fun lastWords(text: String, count: Int) = text.takeLast(lengthOfLastWords(text, count))

  private class FakeConnection(
    private val extracted: ExtractedText?
  ) {
    var extractCalls = 0
    var selectedStart = -1
    var selectedEnd = -1

    val ic: InputConnection = Proxy.newProxyInstance(
      InputConnection::class.java.classLoader,
      arrayOf(InputConnection::class.java)
    ) { _, method, args ->
      when (method.name) {
        "getExtractedText" -> {
          extractCalls++
          return@newProxyInstance extracted
        }
        "setSelection" -> {
          selectedStart = args[0] as Int
          selectedEnd = args[1] as Int
          return@newProxyInstance true
        }
      }
      true
    } as InputConnection
  }

  @Test
  fun includesSpacesAndPunctuationAfterTheWord() {
    assertEquals("world. ", lastWords("Hello world. ", 1))
    assertEquals("don't stop", lastWords("I don't stop", 2))
    assertEquals("दुनिया।", lastWords("नमस्ते दुनिया।", 1))
    assertEquals("😀", lastWords("nice 😀", 1))
  }

  @Test
  fun staysWithinTheText() {
    assertEquals("", lastWords("Hello", 0))
    assertEquals("", lastWords("", 1))
    assertEquals("Hello world", lastWords("Hello world", 9))
  }

  @Test
  fun swipeSessionSnapshotsOnceAndRestoresInitialSelectionOnCancel() {
    val field = ExtractedText().apply {
      text = "Hello beautiful world"
      startOffset = 10
      selectionStart = 16
      selectionEnd = 21
    }
    val fake = FakeConnection(field)
    val session = WordSwipeSession.start(fake.ic)!!
    assertTrue(session.select(fake.ic, 1))
    assertEquals(26, fake.selectedStart)
    assertEquals(31, fake.selectedEnd)

    assertTrue(session.select(fake.ic, 2))
    assertEquals(16, fake.selectedStart)
    assertEquals(31, fake.selectedEnd)

    // Swiping back to 0 restores the original selection and returns false (do not delete).
    assertFalse(session.select(fake.ic, 0))
    assertEquals(26, fake.selectedStart)
    assertEquals(31, fake.selectedEnd)
    // Only a single Binder IPC getExtractedText call for the entire swipe gesture.
    assertEquals(1, fake.extractCalls)
  }

  @Test
  fun nullExtractedTextAndEmptyFieldDoNotReportSelection() {
    val nullFake = FakeConnection(null)
    assertNull(WordSwipeSession.start(nullFake.ic))
    assertFalse(nullFake.ic.selectLastWords(2))

    val emptyField = ExtractedText().apply {
      text = ""
      startOffset = 0
      selectionStart = 0
      selectionEnd = 0
    }
    val emptyFake = FakeConnection(emptyField)
    assertFalse(emptyFake.ic.selectLastWords(1))
  }
}
