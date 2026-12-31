package expo.modules.tinyasr.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.view.View
import kotlin.math.abs
import kotlin.math.sqrt

/** Shows that speech is being heard: the newest sound is on the right, older sound moves left. */
internal class WaveformView(context: Context) : View(context) {
  private val density = resources.displayMetrics.density
  private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    strokeCap = Paint.Cap.ROUND
    strokeWidth = BAR * density
  }

  /** Newest first. */
  private var targets = FloatArray(0)
  private var shown = FloatArray(0)
  private var live = false

  init {
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  fun setColor(color: Int) {
    barPaint.color = color
    invalidate()
  }

  /** Starts from silence each time, and ignores sound while not [listening]. */
  fun setLive(listening: Boolean) {
    if (live == listening) return
    live = listening
    targets.fill(0f)
    shown.fill(0f)
    invalidate()
  }

  fun pushLevel(level: Float) {
    if (!live || targets.isEmpty()) return
    // Silence following silence looks the same, so save the redraw.
    if (level < SILENCE && targets.all { it == 0f }) return
    System.arraycopy(targets, 0, targets, 1, targets.size - 1)
    // Square root lifts quiet speech so it is clearly visible.
    targets[0] = if (level < SILENCE) 0f else sqrt(level.coerceAtMost(1f))
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    val count = (w / (PITCH * density)).toInt().coerceAtLeast(0)
    targets = targets.copyOf(count)
    shown = shown.copyOf(count)
  }

  override fun onDraw(canvas: Canvas) {
    val cy = height / 2f
    val maxHeight = height * 0.7f
    val animate = animationsEnabled()
    var moving = false
    for (i in shown.indices) {
      shown[i] += (targets[i] - shown[i]) * if (animate) 0.3f else 1f
      if (abs(targets[i] - shown[i]) > 0.005f) moving = true
      val half = (shown[i] * maxHeight).coerceAtLeast(0.5f) / 2f
      val x = width - (i + 0.5f) * PITCH * density
      barPaint.alpha = (255 * (1f - 0.7f * i / shown.size)).toInt()
      canvas.drawLine(x, cy - half, x, cy + half, barPaint)
    }
    if (animate && moving) postInvalidateOnAnimation()
  }

  private fun animationsEnabled(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

  private companion object {
    const val BAR = 3f
    const val PITCH = 7f
    const val SILENCE = 0.004f
  }
}
