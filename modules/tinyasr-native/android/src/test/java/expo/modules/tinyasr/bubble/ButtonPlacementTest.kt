package expo.modules.tinyasr.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonPlacementTest {
  private val portrait = ScreenArea(left = 0, top = 100, right = 1080, bottom = 2300)
  private val landscape = ScreenArea(left = 100, top = 0, right = 2300, bottom = 1080)
  private val size = 160

  @Test
  fun goesToTheNearestEdge() {
    assertEquals(0, ButtonPlacement.nearest(300, 900, portrait, size).x(portrait, size))
    assertEquals(920, ButtonPlacement.nearest(500, 900, portrait, size).x(portrait, size))
  }

  @Test
  fun staysWhereItWasLetGo() {
    val placement = ButtonPlacement.nearest(900, 1234, portrait, size)
    assertTrue(placement.y(portrait, size) in 1233..1234)
  }

  @Test
  fun staysOnTheScreenAfterARotation() {
    val lowest = ButtonPlacement.nearest(2000, 9000, portrait, size)
    assertEquals(2140, lowest.y(portrait, size))
    assertEquals(920, lowest.y(landscape, size))
    assertEquals(2140, lowest.x(landscape, size))
    assertEquals(100, ButtonPlacement.nearest(0, -50, portrait, size).y(portrait, size))
  }
}
