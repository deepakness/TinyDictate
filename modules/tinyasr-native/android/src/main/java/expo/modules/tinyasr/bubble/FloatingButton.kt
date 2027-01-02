package expo.modules.tinyasr.bubble

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.TextView
import androidx.annotation.RequiresApi
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.ime.KeyboardTheme
import expo.modules.tinyasr.ime.Phase
import kotlin.math.abs

/**
 * The button and the words next to it, in two small windows over other apps. The words let touches
 * through, and neither takes the focus away from the text field.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class FloatingButton(
  private val service: AccessibilityService,
  private val onTap: () -> Unit,
  private val onHold: () -> Unit
) {
  private val windows = service.getSystemService(WindowManager::class.java)
  private val prefs = service.getSharedPreferences("tinydictate_floating_button", Context.MODE_PRIVATE)
  private val handler = Handler(Looper.getMainLooper())
  private val density = service.resources.displayMetrics.density
  private val size = (FloatingButtonView.SIZE * density).toInt()

  private var theme = KeyboardTheme.resolve(service)
  private var button: FloatingButtonView? = null
  private var words: TextView? = null
  private var slide: ValueAnimator? = null
  private var dragging = false
  private var placement = ButtonPlacement(
    atRight = prefs.getBoolean(KEY_AT_RIGHT, true),
    height = prefs.getFloat(KEY_HEIGHT, ButtonPlacement().height)
  )
  private val buttonParams = layoutParams(LayoutParams.FLAG_NOT_FOCUSABLE)
  private val wordsParams = layoutParams(LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE)
  private val clearWords = Runnable { removeWords() }

  val isShown: Boolean
    get() = button != null

  fun show(phase: Phase) {
    val current = KeyboardTheme.resolve(service)
    if (button != null && current != theme) hide()
    theme = current
    if (button == null) {
      val view = FloatingButtonView(service, theme)
      followTouches(view)
      view.setOnClickListener {
        it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        onTap()
      }
      view.setOnLongClickListener {
        // Before the button goes away. Android would only do it afterwards.
        it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onHold()
        true
      }
      if (!add(view, buttonParams)) return
      button = view
      if (ValueAnimator.areAnimatorsEnabled()) {
        view.scaleX = 0.4f
        view.scaleY = 0.4f
        view.alpha = 0f
        view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(180).start()
      }
    }
    button?.isHapticFeedbackEnabled = DictationSettings.load(service).hapticFeedback
    if (!dragging && slide?.isRunning != true) place()
    button?.showPhase(phase)
  }

  fun hide() {
    slide?.cancel()
    dragging = false
    button?.let { windows.removeViewImmediate(it) }
    button = null
  }

  /** Also works after the button is gone, so a message about hiding it can still be read. */
  fun remove() {
    hide()
    removeWords()
  }

  fun showPhase(phase: Phase) {
    button?.showPhase(phase)
  }

  fun showLevel(level: Float) {
    button?.showLevel(level)
  }

  /** The words that are not in the text field yet. */
  fun showWords(text: String) {
    handler.removeCallbacks(clearWords)
    if (text.isBlank()) removeWords() else showText(text.trim(), theme.text, TextUtils.TruncateAt.START)
  }

  fun showMessage(text: String, isError: Boolean = false) {
    handler.removeCallbacks(clearWords)
    showText(text, if (isError) theme.danger else theme.text, TextUtils.TruncateAt.END)
    // For someone using TalkBack, whose focus is in the text field.
    words?.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    handler.postDelayed(clearWords, MESSAGE_MS)
  }

  /** After a rotation, or when the theme changed. */
  fun refresh(phase: Phase) {
    removeWords()
    if (isShown) show(phase)
  }

  private fun showText(text: String, color: Int, cut: TextUtils.TruncateAt) {
    val view = words ?: TextView(service).apply {
      val side = (14 * density).toInt()
      val top = (9 * density).toInt()
      setPadding(side, top, side, top)
      textSize = 15f
      maxWidth = (MAX_WORDS_WIDTH * density).toInt()
      background = GradientDrawable().apply {
        cornerRadius = 16 * density
        setColor(theme.key)
        setStroke(density.toInt().coerceAtLeast(1), theme.keyQuiet)
      }
    }
    view.setTextColor(color)
    // Only one line can be cut at the start, where the oldest words are.
    val oneLine = cut == TextUtils.TruncateAt.START
    view.isSingleLine = oneLine
    if (!oneLine) view.maxLines = 4
    view.ellipsize = cut
    view.text = text

    view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    val area = screenArea()
    val buttonY = if (isShown) buttonParams.y else placement.y(area, size)
    wordsParams.x = if (placement.atRight) {
      (area.right - size - view.measuredWidth).coerceAtLeast(area.left)
    } else {
      area.left + size
    }
    wordsParams.y = buttonY + (size - view.measuredHeight) / 2
    if (words == null) {
      if (add(view, wordsParams)) words = view
    } else {
      windows.updateViewLayout(view, wordsParams)
    }
  }

  private fun removeWords() {
    handler.removeCallbacks(clearWords)
    words?.let { windows.removeViewImmediate(it) }
    words = null
  }

  private fun add(view: View, params: LayoutParams): Boolean = try {
    windows.addView(view, params)
    true
  } catch (_: WindowManager.BadTokenException) {
    false // The service was just turned off.
  }

  private fun place() {
    val view = button ?: return
    val area = screenArea()
    buttonParams.x = placement.x(area, size)
    buttonParams.y = placement.y(area, size)
    windows.updateViewLayout(view, buttonParams)
  }

  @SuppressLint("ClickableViewAccessibility") // Taps still go through performClick.
  private fun followTouches(view: View) {
    val slop = ViewConfiguration.get(service).scaledTouchSlop
    var startX = 0f
    var startY = 0f
    var fromX = 0
    var fromY = 0
    view.setOnTouchListener { _, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          slide?.cancel()
          startX = event.rawX
          startY = event.rawY
          fromX = buttonParams.x
          fromY = buttonParams.y
          dragging = false
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - startX
          val dy = event.rawY - startY
          if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
            dragging = true
            removeWords()
            // Tells the view that this is neither a tap nor a long press.
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            view.onTouchEvent(cancel)
            cancel.recycle()
          }
          if (dragging && button === view) {
            buttonParams.x = fromX + dx.toInt()
            buttonParams.y = fromY + dy.toInt()
            windows.updateViewLayout(view, buttonParams)
          }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
          settle()
          dragging = false
          return@setOnTouchListener true
        }
      }
      dragging
    }
  }

  /** Moves to the nearest edge, so it covers as little as possible. */
  private fun settle() {
    val view = button ?: return
    val area = screenArea()
    placement = ButtonPlacement.nearest(buttonParams.x, buttonParams.y, area, size)
    prefs.edit().putBoolean(KEY_AT_RIGHT, placement.atRight).putFloat(KEY_HEIGHT, placement.height).apply()
    val fromX = buttonParams.x
    val fromY = buttonParams.y
    val toX = placement.x(area, size)
    val toY = placement.y(area, size)
    slide = ValueAnimator.ofFloat(0f, 1f).apply {
      duration = 180
      addUpdateListener {
        if (button !== view) return@addUpdateListener
        val part = it.animatedValue as Float
        buttonParams.x = fromX + ((toX - fromX) * part).toInt()
        buttonParams.y = fromY + ((toY - fromY) * part).toInt()
        windows.updateViewLayout(view, buttonParams)
      }
      start()
    }
  }

  private fun screenArea(): ScreenArea {
    val metrics = windows.currentWindowMetrics
    val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
      WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
    )
    return ScreenArea(
      left = metrics.bounds.left + bars.left,
      top = metrics.bounds.top + bars.top,
      right = metrics.bounds.right - bars.right,
      bottom = metrics.bounds.bottom - bars.bottom
    )
  }

  private fun layoutParams(flags: Int) = LayoutParams(
    LayoutParams.WRAP_CONTENT,
    LayoutParams.WRAP_CONTENT,
    LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    flags or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    PixelFormat.TRANSLUCENT
  ).apply {
    gravity = Gravity.TOP or Gravity.LEFT
    // Positions count from the corner of the screen, not from below the status bar.
    fitInsetsTypes = 0
    layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    title = "TinyDictate"
  }

  private companion object {
    const val KEY_AT_RIGHT = "at_right"
    const val KEY_HEIGHT = "height"
    const val MAX_WORDS_WIDTH = 250
    const val MESSAGE_MS = 3_500L
  }
}
