package expo.modules.tinyasr.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sound ripples outward from the microphone button: the bars next to it show the current level,
 * the ones further out show the recent past. At rest it is a quiet row of dots.
 */
internal class WaveformView(context: Context) : View(context) {
  enum class Mode { REST, LIVE, BUSY }

  private val density = resources.displayMetrics.density
  private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
  private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)

  private var targets = FloatArray(0)
  private var shown = FloatArray(0)
  private var haloShown = 0f
  private var mode = Mode.REST
  private var restColor = 0
  private var liveColor = 0

  /** Radius around the center kept free for the microphone button. */
  var centerRadius = 0f

  /** Current corner radius of the microphone button, so its glow always has the same shape. */
  var centerCorner: () -> Float = { centerRadius }

  init {
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  fun setColors(rest: Int, live: Int) {
    restColor = rest
    liveColor = live
    invalidate()
  }

  fun setMode(next: Mode) {
    if (mode == next) return
    mode = next
    if (next != Mode.LIVE) targets.fill(0f)
    invalidate()
  }

  fun pushLevel(level: Float) {
    if (mode != Mode.LIVE || targets.isEmpty()) return
    // Silence following silence looks the same, so save the redraw.
    if (level < SILENCE && targets.all { it == 0f }) return
    System.arraycopy(targets, 0, targets, 1, targets.size - 1)
    // Square root lifts quiet speech so it is clearly visible.
    targets[0] = if (level < SILENCE) 0f else sqrt(level.coerceAtMost(1f))
    invalidate()
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    val perSide = (((w / 2f) - centerRadius - GAP * density) / (PITCH * density)).toInt().coerceAtLeast(0)
    targets = FloatArray(perSide)
    shown = FloatArray(perSide)
  }

  override fun onDraw(canvas: Canvas) {
    val cx = width / 2f
    val cy = height / 2f
    val animate = animationsEnabled()
    var moving = false

    val haloTarget = if (mode == Mode.LIVE) 0.35f + 0.65f * (targets.firstOrNull() ?: 0f) else 0f
    haloShown += (haloTarget - haloShown) * if (animate) 0.2f else 1f
    if (abs(haloTarget - haloShown) > 0.01f) moving = true
    if (haloShown > 0.01f) {
      haloPaint.color = liveColor
      haloPaint.alpha = 38
      val spread = haloShown * HALO * density
      val half = centerRadius + spread
      val corner = centerCorner() + spread
      canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, corner, corner, haloPaint)
    }

    val now = SystemClock.uptimeMillis()
    val minHeight = BAR * density
    val maxHeight = height * 0.62f
    barPaint.strokeWidth = BAR * density
    for (i in shown.indices) {
      val target = if (mode == Mode.BUSY && animate) {
        val phase = now / 900.0 * 2 * PI - i * 0.55
        (0.10 + 0.10 * sin(phase)).toFloat()
      } else {
        targets[i]
      }
      shown[i] += (target - shown[i]) * if (animate) 0.24f else 1f
      if (abs(target - shown[i]) > 0.005f) moving = true

      val fade = 1f - i / shown.size.toFloat()
      val half = (shown[i] * maxHeight * (0.45f + 0.55f * fade)).coerceAtLeast(0.5f) / 2f
      val offset = centerRadius + (GAP + i * PITCH) * density + minHeight / 2f
      barPaint.color = if (mode == Mode.REST) restColor else liveColor
      barPaint.alpha = ((if (mode == Mode.REST) 0.45f else 0.95f) * fade * 255).toInt()
      canvas.drawLine(cx - offset, cy - half, cx - offset, cy + half, barPaint)
      canvas.drawLine(cx + offset, cy - half, cx + offset, cy + half, barPaint)
    }

    if (animate && (moving || mode == Mode.BUSY)) postInvalidateOnAnimation()
  }

  private fun animationsEnabled(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

  private companion object {
    const val BAR = 3f
    const val PITCH = 7f
    const val GAP = 26f
    const val HALO = 14f
    const val SILENCE = 0.004f
  }
}
