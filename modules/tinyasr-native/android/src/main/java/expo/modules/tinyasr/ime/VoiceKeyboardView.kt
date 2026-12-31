package expo.modules.tinyasr.ime

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import expo.modules.tinyasr.R

/** What the keyboard is doing right now. */
internal enum class Phase { IDLE, PREPARING, LISTENING, DETECTING, FINISHING }

/** Icon and spoken label for the enter key, chosen from what the text field asks for. */
internal data class EnterKey(val icon: Int, val label: Int)

internal data class LanguageOption(val label: String, val selected: Boolean, val onSelect: () -> Unit)

internal data class Notice(val title: Int, val action: Int, val onAction: () -> Unit)

/**
 * The voice keyboard's UI. It only draws state and reports taps; [TinyDictateImeService] decides
 * what they mean.
 *
 *   language ▾                     undo  settings
 *                 ····  ( mic )  ····
 *                     Tap to speak
 *   ⌨  [         space / cancel         ]  ⌫   ↵
 *
 * The language list and setup notices replace the middle section, so the height never jumps.
 */
@SuppressLint("ViewConstructor")
internal class VoiceKeyboardView(
  context: Context,
  private val theme: KeyboardTheme,
  private val actions: Actions
) : LinearLayout(context) {

  interface Actions {
    fun onMic()
    fun onLanguage()
    fun onCycleLanguage()
    fun onSettings()
    fun onUndo()
    fun onSwitchKeyboard()
    fun onPickKeyboard()
    fun onSpaceOrCancel()
    fun onBackspace()
    fun onEnter()
    fun onKeyFeedback(view: View)
  }

  private val landscape =
    resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

  private val languageLabel = text(14f, theme.text, bold = true).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
  }
  private val languageChip: View
  private val undoButton: View
  private val waveform = WaveformView(context)
  private val micShape = GradientDrawable().apply {
    setColor(theme.accent)
    cornerRadius = dp(MIC_SIZE) / 2f
  }
  private val micButton: ImageView
  private val status = text(14f, theme.textMuted)
  private val stage: View
  private val languagePanel = ScrollView(context)
  private val noticePanel = LinearLayout(context)
  private val spaceLabel = text(14f, theme.textMuted)
  private val enterIcon: ImageView

  /** System areas that this view, rather than its window, has to keep free. */
  private var receivedInsets = Insets.NONE

  val isLanguagePanelOpen: Boolean
    get() = languagePanel.visibility == VISIBLE

  init {
    orientation = VERTICAL
    setBackgroundColor(theme.background)
    setPadding(dp(PADDING), dp(PADDING), dp(PADDING), dp(PADDING))
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
      receivedInsets = insets.getInsets(SYSTEM_AREAS)
      avoidSystemKeys()
      insets
    }

    // Top row
    languageChip = LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(14), 0, dp(8), 0)
      background = keyBackground(theme.keyQuiet, dp(20))
      addView(languageLabel)
      addView(icon(R.drawable.td_chevron_down, theme.textMuted), LayoutParams(dp(20), dp(20)).apply {
        marginStart = dp(2)
      })
      tap { actions.onLanguage() }
      setOnLongClickListener {
        actions.onKeyFeedback(it)
        actions.onCycleLanguage()
        true
      }
    }
    undoButton = LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(10), 0, dp(14), 0)
      background = keyBackground(theme.keyQuiet, dp(20))
      contentDescription = context.getString(R.string.td_cd_undo)
      visibility = GONE
      addView(icon(R.drawable.td_undo, theme.text), LayoutParams(dp(18), dp(18)).apply {
        marginEnd = dp(6)
      })
      addView(text(14f, theme.text, bold = true).apply { setText(R.string.td_key_undo) })
      tap { actions.onUndo() }
    }
    val settingsButton = FrameLayout(context).apply {
      background = keyBackground(0, dp(20))
      contentDescription = context.getString(R.string.td_cd_settings)
      addView(icon(R.drawable.td_tune, theme.textMuted), centered(22))
      tap { actions.onSettings() }
    }
    addView(LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      addView(FrameLayout(context).apply {
        addView(languageChip, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(40)))
      }, LayoutParams(0, dp(40), 1f))
      addView(undoButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(40)))
      addView(settingsButton, LayoutParams(dp(44), dp(44)).apply { marginStart = dp(4) })
    }, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)).apply {
      marginStart = dp(KEY_GAP)
      marginEnd = dp(KEY_GAP)
    })

    // Middle: microphone, or language list, or setup notice
    waveform.centerRadius = dp(MIC_SIZE) / 2f
    waveform.centerCorner = { micShape.cornerRadius }
    waveform.setColors(rest = theme.textMuted, live = theme.accent)
    micButton = ImageView(context).apply {
      scaleType = ImageView.ScaleType.FIT_CENTER
      val inset = dp((MIC_SIZE - 34) / 2)
      setPadding(inset, inset, inset, inset)
      background = RippleDrawable(ColorStateList.valueOf(theme.ripple), micShape, null)
      tap { actions.onMic() }
    }
    status.apply {
      gravity = Gravity.CENTER
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
      accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    stage = LinearLayout(context).apply {
      orientation = VERTICAL
      gravity = Gravity.CENTER
      addView(FrameLayout(context).apply {
        addView(waveform, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(micButton, centered(MIC_SIZE))
      }, LayoutParams(LayoutParams.MATCH_PARENT, dp(if (landscape) MIC_SIZE + 4 else MIC_SIZE + 32)))
      if (!landscape) addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    languagePanel.apply {
      visibility = GONE
      isVerticalFadingEdgeEnabled = true
    }
    noticePanel.apply {
      orientation = VERTICAL
      gravity = Gravity.CENTER
      visibility = GONE
    }
    addView(FrameLayout(context).apply {
      val fill = { FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT) }
      addView(stage, fill())
      addView(languagePanel, fill())
      addView(noticePanel, fill())
    }, LayoutParams(LayoutParams.MATCH_PARENT, dp(if (landscape) 88 else 156)).apply {
      topMargin = dp(4)
      bottomMargin = dp(8)
    })

    // Bottom row
    enterIcon = icon(R.drawable.td_enter, theme.onAccent)
    addView(LinearLayout(context).apply {
      addView(iconKey(R.drawable.td_keyboard, R.string.td_cd_keyboard).apply {
        tap { actions.onSwitchKeyboard() }
        setOnLongClickListener {
          actions.onPickKeyboard()
          true
        }
      }, keyParams(1.3f))
      addView(FrameLayout(context).apply {
        background = keyBackground(theme.key, dp(KEY_RADIUS))
        addView(spaceLabel, FrameLayout.LayoutParams(
          LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        tap { actions.onSpaceOrCancel() }
      }, keyParams(4f))
      addView(iconKey(R.drawable.td_backspace, R.string.td_cd_backspace).apply {
        repeatWhileHeld { actions.onBackspace() }
      }, keyParams(1.3f))
      addView(FrameLayout(context).apply {
        background = keyBackground(theme.accent, dp(KEY_RADIUS))
        addView(enterIcon, centered(22))
        tap { actions.onEnter() }
      }, keyParams(1.3f))
    }, LayoutParams(LayoutParams.MATCH_PARENT, dp(if (landscape) 42 else 50)))

    showPhase(Phase.IDLE)
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    avoidSystemKeys()
    ViewCompat.requestApplyInsets(this)
  }

  /**
   * Keeps the keys clear of the system's own. From Android 15 the keyboard is drawn behind the
   * navigation bar and receives its size here. Before that the window reserves the space itself and
   * passes nothing on, so the full size has to come from the window.
   */
  private fun avoidSystemKeys() {
    val window = ViewCompat.getRootWindowInsets(this)?.getInsets(SYSTEM_AREAS) ?: Insets.NONE
    val padding = dp(PADDING)
    setPadding(
      padding + receivedInsets.left,
      padding,
      padding + receivedInsets.right,
      bottomPadding(window.bottom, receivedInsets.bottom, padding, dp(SYSTEM_KEYS_HEIGHT))
    )
  }

  fun showPhase(phase: Phase) {
    val active = phase != Phase.IDLE
    val stoppable = active && phase != Phase.FINISHING

    waveform.setMode(
      when (phase) {
        Phase.IDLE -> WaveformView.Mode.REST
        Phase.LISTENING, Phase.DETECTING -> WaveformView.Mode.LIVE
        Phase.PREPARING, Phase.FINISHING -> WaveformView.Mode.BUSY
      }
    )
    micButton.setImageDrawable(
      context.getDrawable(if (stoppable) R.drawable.td_stop else R.drawable.td_mic)?.mutate()?.apply {
        setTint(theme.onAccent)
      }
    )
    micButton.contentDescription =
      context.getString(if (stoppable) R.string.td_cd_stop else R.string.td_cd_start)
    micButton.alpha = if (phase == Phase.FINISHING) 0.6f else 1f
    ObjectAnimator.ofFloat(
      micShape, "cornerRadius", micShape.cornerRadius, dp(MIC_SIZE) * if (stoppable) 0.34f else 0.5f
    ).setDuration(180).start()

    spaceLabel.setText(if (active) R.string.td_key_cancel else R.string.td_key_space)
    spaceLabel.setTextColor(if (active) theme.text else theme.textMuted)
    showStatus(
      context.getString(
        when (phase) {
          Phase.IDLE -> R.string.td_status_idle
          Phase.PREPARING -> R.string.td_status_preparing
          Phase.LISTENING -> R.string.td_status_listening
          Phase.DETECTING -> R.string.td_status_detecting
          Phase.FINISHING -> R.string.td_status_finishing
        }
      )
    )
  }

  fun showStatus(message: String, isError: Boolean = false) {
    status.text = message
    status.setTextColor(if (isError) theme.danger else theme.textMuted)
  }

  fun showLevel(level: Float) = waveform.pushLevel(level)

  fun showLanguage(label: String) {
    languageLabel.text = label
    languageChip.contentDescription = context.getString(R.string.td_cd_language, label)
  }

  fun showUndo(visible: Boolean) {
    undoButton.visibility = if (visible) VISIBLE else GONE
  }

  fun showEnterKey(key: EnterKey) {
    enterIcon.setImageDrawable(context.getDrawable(key.icon)?.mutate()?.apply { setTint(theme.onAccent) })
    (enterIcon.parent as View).contentDescription = context.getString(key.label)
  }

  /** Replaces the microphone with a message and one button; `null` brings the microphone back. */
  fun showNotice(notice: Notice?) {
    noticePanel.removeAllViews()
    if (notice != null) {
      noticePanel.addView(text(15f, theme.text, bold = true).apply {
        setText(notice.title)
        gravity = Gravity.CENTER
      })
      noticePanel.addView(text(14f, theme.onAccent, bold = true).apply {
        setText(notice.action)
        gravity = Gravity.CENTER
        setPadding(dp(20), 0, dp(20), 0)
        background = keyBackground(theme.accent, dp(22))
        tap { notice.onAction() }
      }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(44)).apply {
        topMargin = dp(if (landscape) 8 else 14)
        gravity = Gravity.CENTER_HORIZONTAL
      })
    }
    noticePanel.visibility = if (notice != null) VISIBLE else GONE
    updateStage()
  }

  fun openLanguages(options: List<LanguageOption>) {
    val list = LinearLayout(context).apply { orientation = VERTICAL }
    for (pair in options.chunked(2)) {
      list.addView(LinearLayout(context).apply {
        for (option in pair) addView(languageCell(option), keyParams(1f))
        if (pair.size == 1) addView(View(context), keyParams(1f))
      }, LayoutParams(LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(6) })
    }
    languagePanel.removeAllViews()
    languagePanel.addView(list)
    languagePanel.scrollTo(0, 0)
    languagePanel.visibility = VISIBLE
    updateStage()
  }

  fun closeLanguages() {
    languagePanel.visibility = GONE
    updateStage()
  }

  private fun updateStage() {
    val covered = languagePanel.visibility == VISIBLE || noticePanel.visibility == VISIBLE
    stage.visibility = if (covered) INVISIBLE else VISIBLE
    if (languagePanel.visibility == VISIBLE) noticePanel.visibility = GONE
    else if (noticePanel.childCount > 0) noticePanel.visibility = VISIBLE
  }

  private fun languageCell(option: LanguageOption): View =
    text(14f, if (option.selected) theme.onAccent else theme.text, bold = option.selected).apply {
      text = option.label
      gravity = Gravity.CENTER
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.END
      isSelected = option.selected
      setPadding(dp(10), 0, dp(10), 0)
      background = keyBackground(if (option.selected) theme.accent else theme.key, dp(KEY_RADIUS))
      tap { option.onSelect() }
    }

  private fun iconKey(drawable: Int, description: Int) = FrameLayout(context).apply {
    background = keyBackground(theme.keyQuiet, dp(KEY_RADIUS))
    contentDescription = context.getString(description)
    addView(icon(drawable, theme.text), centered(22))
  }

  private fun icon(drawable: Int, tint: Int) = ImageView(context).apply {
    setImageDrawable(context.getDrawable(drawable)?.mutate()?.apply { setTint(tint) })
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
  }

  private fun keyBackground(color: Int, radius: Int): RippleDrawable {
    val shape = GradientDrawable().apply {
      setColor(color)
      cornerRadius = radius.toFloat()
    }
    val mask = GradientDrawable().apply {
      setColor(-1)
      cornerRadius = radius.toFloat()
    }
    return RippleDrawable(ColorStateList.valueOf(theme.ripple), shape, mask)
  }

  private fun keyParams(weight: Float) = LayoutParams(0, LayoutParams.MATCH_PARENT, weight).apply {
    marginStart = dp(KEY_GAP)
    marginEnd = dp(KEY_GAP)
  }

  private fun centered(size: Int) = FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER)

  private fun View.tap(action: () -> Unit) {
    setOnClickListener {
      actions.onKeyFeedback(it)
      action()
    }
  }

  /** One action per tap (also from TalkBack), repeating while the key is held down. */
  @SuppressLint("ClickableViewAccessibility")
  private fun View.repeatWhileHeld(action: () -> Unit) {
    var repeated = false
    val repeat = object : Runnable {
      override fun run() {
        repeated = true
        action()
        postDelayed(this, REPEAT_INTERVAL_MS)
      }
    }
    setOnClickListener {
      if (!repeated) {
        actions.onKeyFeedback(it)
        action()
      }
    }
    setOnTouchListener { _, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          repeated = false
          postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(repeat)
      }
      false
    }
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

  private companion object {
    const val PADDING = 8
    const val MIC_SIZE = 76
    const val KEY_RADIUS = 10
    const val KEY_GAP = 3

    /** Height of the strip where Android draws its globe key and hide arrow. */
    const val SYSTEM_KEYS_HEIGHT = 48
    val SYSTEM_AREAS = WindowInsetsCompat.Type.navigationBars() or
      WindowInsetsCompat.Type.captionBar() or
      WindowInsetsCompat.Type.displayCutout()
    const val REPEAT_INTERVAL_MS = 55L
  }
}

/**
 * With gesture navigation Android reports only the thin gesture bar, but draws a taller strip with
 * its globe key and hide arrow. [systemKeys] is the height of that strip.
 *
 * @param window bottom system area of the whole window
 * @param received the part of it that the window has not already reserved
 */
internal fun bottomPadding(window: Int, received: Int, padding: Int, systemKeys: Int): Int {
  if (window <= 0 && received <= 0) return padding
  val reservedByWindow = (window - received).coerceAtLeast(0)
  return maxOf(window, received, systemKeys) + padding - reservedByWindow
}
