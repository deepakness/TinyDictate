package expo.modules.tinyasr.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class WordSelectionTest {
  private fun lastWords(text: String, count: Int) = text.takeLast(lengthOfLastWords(text, count))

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
}
