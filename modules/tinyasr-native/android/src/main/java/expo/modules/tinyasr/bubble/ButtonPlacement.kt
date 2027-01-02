package expo.modules.tinyasr.bubble

/** Where the button is: at the left or right edge, [height] of the way down. Survives rotation. */
internal data class ButtonPlacement(val atRight: Boolean = true, val height: Float = 0.45f) {
  fun x(area: ScreenArea, size: Int): Int = if (atRight) area.right - size else area.left

  fun y(area: ScreenArea, size: Int): Int {
    val room = (area.bottom - area.top - size).coerceAtLeast(0)
    return area.top + (room * height.coerceIn(0f, 1f)).toInt()
  }

  companion object {
    /** The nearest edge to where the button was let go. */
    fun nearest(x: Int, y: Int, area: ScreenArea, size: Int): ButtonPlacement {
      val room = (area.bottom - area.top - size).coerceAtLeast(1)
      return ButtonPlacement(
        atRight = x + size / 2 >= (area.left + area.right) / 2,
        height = ((y - area.top) / room.toFloat()).coerceIn(0f, 1f)
      )
    }
  }
}

/** The part of the screen without system bars and cutouts. */
internal data class ScreenArea(val left: Int, val top: Int, val right: Int, val bottom: Int)
