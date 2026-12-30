package expo.modules.tinyasr.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class BottomPaddingTest {
  private fun padding(window: Int, received: Int) = bottomPadding(window, received, 8, 48)

  @Test
  fun clearsTheGlobeKeyWithGestureNavigation() {
    assertEquals(56, padding(window = 24, received = 24)) // Android 15 and later
    assertEquals(32, padding(window = 24, received = 0)) // earlier: the window reserves the other 24
  }

  @Test
  fun sitsAboveNavigationButtons() {
    assertEquals(56, padding(window = 48, received = 48))
    assertEquals(8, padding(window = 48, received = 0))
  }

  @Test
  fun staysCompactWithoutASystemBar() = assertEquals(8, padding(window = 0, received = 0))
}
