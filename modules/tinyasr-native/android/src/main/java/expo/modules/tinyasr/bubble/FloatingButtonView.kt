package expo.modules.tinyasr.bubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import expo.modules.tinyasr.R
import expo.modules.tinyasr.ime.KeyboardTheme
import expo.modules.tinyasr.ime.Phase
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** A rounded square with sound bars that move with the voice. Nothing moves while it waits. */
internal class FloatingButtonView(context: Context, theme: KeyboardTheme) : View(context) {
  private val density = resources.displayMetrics.density
  private val body = RectF()
  private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.accent }
  private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.accent }
  private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = theme.onAccent
    alpha = 50
    style = Paint.Style.STROKE
    strokeWidth = density
  }
  private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = theme.onAccent
    strokeCap = Paint.Cap.ROUND
    strokeWidth = BAR * density
  }

  private var phase = Phase.IDLE
  private var level = 0f
  private var shownLevel = 0f

  init {
    isClickable = true
    isLongClickable = true
    describe()
  }

  fun showPhase(next: Phase) {
    if (phase == next) return
    phase = next
    level = 0f
    describe()
    invalidate()
  }

  fun showLevel(next: Float) {
    if (phase != Phase.LISTENING && phase != Phase.DETECTING) return
    // Square root lifts quiet speech so it is clearly visible.
    level = sqrt(next.coerceIn(0f, 1f))
    invalidate()
  }

  private fun describe() {
    contentDescription = context.getString(
      when (phase) {
        Phase.IDLE -> R.string.td_cd_start
        Phase.PREPARING -> R.string.td_status_preparing
        Phase.LISTENING, Phase.DETECTING -> R.string.td_cd_stop
        Phase.FINISHING -> R.string.td_status_finishing
      }
    )
  }

  override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
    super.onInitializeAccessibilityNodeInfo(info)
    info.className = "android.widget.Button"
    val label = if (phase == Phase.IDLE) R.string.td_button_hide else R.string.td_cd_cancel
    info.addAction(
      AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(label))
    )
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val size = (SIZE * density).toInt()
    setMeasuredDimension(size, size)
  }

  override fun onDraw(canvas: Canvas) {
    val moves = ValueAnimator.areAnimatorsEnabled()
    val seconds = SystemClock.uptimeMillis() % 60_000 / 1000f
    shownLevel += (level - shownLevel) * if (moves) 0.25f else 1f

    val cx = width / 2f
    val cy = height / 2f
    val half = BODY * density / 2f
    val radius = RADIUS * density
    val listening = phase == Phase.LISTENING || phase == Phase.DETECTING
    if (listening) {
      val grow = (2f + 6f * shownLevel) * density
      haloPaint.alpha = 70
      body.set(cx - half - grow, cy - half - grow, cx + half + grow, cy + half + grow)
      canvas.drawRoundRect(body, radius + grow, radius + grow, haloPaint)
    }
    bodyPaint.alpha = if (phase == Phase.IDLE && !isPressed) 225 else 255
    body.set(cx - half, cy - half, cx + half, cy + half)
    canvas.drawRoundRect(body, radius, radius, bodyPaint)
    canvas.drawRoundRect(body, radius, radius, edgePaint)

    barPaint.alpha = if (phase == Phase.PREPARING && moves) {
      (165 + 90 * sin(seconds * 2 * PI.toFloat())).toInt()
    } else {
      255
    }
    for (i in SHAPE.indices) {
      val wave = if (moves) sin(seconds * 9f - i * 1.1f) else 0f
      val height = when (phase) {
        Phase.IDLE, Phase.PREPARING -> SHAPE[i]
        Phase.LISTENING, Phase.DETECTING -> (0.14f + shownLevel * (SHAPE[i] + 0.2f * wave)).coerceIn(0.1f, 1f)
        Phase.FINISHING -> 0.4f + 0.25f * wave
      }
      val x = cx + (i - (SHAPE.size - 1) / 2f) * PITCH * density
      val reach = height * BARS * density / 2f
      canvas.drawLine(x, cy - reach, x, cy + reach, barPaint)
    }
    if (moves && phase != Phase.IDLE) postInvalidateOnAnimation()
  }

  override fun drawableStateChanged() {
    super.drawableStateChanged()
    invalidate()
  }

  companion object {
    /** The touch area, with room for the halo around the visible square. */
    const val SIZE = 64f
    private const val BODY = 46f
    private const val RADIUS = 15f
    private const val BARS = 22f
    private const val BAR = 3.5f
    private const val PITCH = 6.5f
    private val SHAPE = floatArrayOf(0.35f, 0.75f, 1f, 0.55f, 0.3f)
  }
}
