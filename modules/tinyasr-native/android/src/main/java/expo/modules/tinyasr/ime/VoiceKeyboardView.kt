package expo.modules.tinyasr.ime

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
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
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.TextViewCompat
import expo.modules.tinyasr.R

/** What the keyboard is doing right now. */
internal enum class Phase { IDLE, PREPARING, LISTENING, DETECTING, FINISHING }

/** Icon and spoken label for the enter key, chosen from what the text field asks for. */
internal data class EnterKey(val icon: Int, val label: Int)

internal data class LanguageOption(val label: String, val selected: Boolean, val onSelect: () -> Unit)

internal data class Notice(val title: Int, val action: Int, val onAction: () -> Unit)

/**
 * The voice keyboard's UI: one row of keys, so the app underneath stays visible. It only draws
 * state and reports taps; [TinyDictateImeService] decides what they mean.
 *
 *   ready      ⌨  Auto ▾  Ready    ↶  ⌫  ↵  [ mic ]
 *   speaking   ✕  ıllıılıllı  Auto · Hindi ▾  [ stop ]
 *
 * Setup notices and messages replace the row, so the height never jumps. Only the language chip
 * opens a second row above it.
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
    fun onCancel()
    fun onBackspace()
    fun onSelectWords(count: Int): Boolean
    fun onEnter()
    fun onKeyFeedback(view: View)
  }

  private val languageLabel = text(14f, theme.text, bold = true).apply {
    maxLines = 1
    maxWidth = dp(120)
    ellipsize = TextUtils.TruncateAt.END
  }
  private val languageChip: View
  private val languageRow = LinearLayout(context)
  private val languageList = LinearLayout(context)
  private val languageScroll = HorizontalScrollView(context)

  private val keyRow = LinearLayout(context)
  private val keyboardKey: View
  private val cancelKey: View
  private val waveform = WaveformView(context)
  private val progress = text(14f, theme.textMuted).apply {
    gravity = Gravity.CENTER
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
  }
  private val activity = FrameLayout(context)
  private val ready = text(14f, theme.textMuted).apply {
    gravity = Gravity.CENTER
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
  }
  private val undoKey: View
  private val backspaceKey: View
  private val enterKey: View
  private val enterIcon = icon(R.drawable.td_enter, theme.text)
  private val micKey: View
  private val micIcon = icon(R.drawable.td_mic, theme.onAccent)

  /** Takes the place of [keyRow] for setup notices and messages. */
  private val messageRow = LinearLayout(context)
  private var notice: Notice? = null
  private val clearMessage = Runnable { showKeys() }

  /** System areas that this view, rather than its window, has to keep free. */
  private var receivedInsets = Insets.NONE

  val isLanguagePanelOpen: Boolean
    get() = languageRow.visibility == VISIBLE

  init {
    orientation = VERTICAL
    setBackgroundColor(theme.background)
    setPadding(dp(PADDING), dp(PADDING), dp(PADDING), dp(PADDING))
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
      receivedInsets = insets.getInsets(SYSTEM_AREAS)
      avoidSystemKeys()
      insets
    }

    // Second row, only while choosing a language
    languageScroll.apply {
      isHorizontalScrollBarEnabled = false
      isHorizontalFadingEdgeEnabled = true
      addView(languageList)
    }
    languageRow.apply {
      visibility = GONE
      addView(languageScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
      addView(iconKey(icon(R.drawable.td_tune, theme.text), R.string.td_cd_settings).apply {
        tap { actions.onSettings() }
      }, key(KEY_WIDTH))
    }
    addView(languageRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(ROW_HEIGHT)).apply {
      bottomMargin = dp(KEY_GAP)
    })

    // The keys
    keyboardKey = iconKey(icon(R.drawable.td_keyboard, theme.text), R.string.td_cd_keyboard).apply {
      tap { actions.onSwitchKeyboard() }
      setOnLongClickListener {
        actions.onPickKeyboard()
        true
      }
    }
    cancelKey = iconKey(icon(R.drawable.td_close, theme.text), R.string.td_cd_cancel).apply {
      tap { actions.onCancel() }
    }
    languageChip = LinearLayout(context).apply {
      gravity = Gravity.CENTER_VERTICAL
      setPadding(dp(12), 0, dp(6), 0)
      background = keyBackground(theme.keyQuiet)
      // The weight lets a long name shrink instead of pushing the arrow out.
      addView(languageLabel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))
      addView(icon(R.drawable.td_chevron_down, theme.textMuted), LayoutParams(dp(20), dp(20)))
      tap { actions.onLanguage() }
      setOnLongClickListener {
        actions.onKeyFeedback(it)
        actions.onCycleLanguage()
        true
      }
    }
    waveform.setColor(theme.accent)
    activity.apply {
      accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
      progress.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      addView(waveform, fill())
      addView(progress, fill())
    }
    undoKey = iconKey(icon(R.drawable.td_undo, theme.text), R.string.td_cd_undo).apply {
      tap { actions.onUndo() }
    }
    backspaceKey = iconKey(icon(R.drawable.td_backspace, theme.text), R.string.td_cd_backspace).apply {
      repeatWhileHeld(onSwipe = actions::onSelectWords) { actions.onBackspace() }
    }
    enterKey = iconKey(enterIcon, R.string.td_cd_enter).apply { tap { actions.onEnter() } }
    micKey = iconKey(micIcon, R.string.td_cd_start, theme.accent, size = 24).apply {
      tap { actions.onMic() }
    }

    keyRow.apply {
      addView(keyboardKey, LayoutParams(dp(KEY_WIDTH), LayoutParams.MATCH_PARENT))
      addView(cancelKey, LayoutParams(dp(KEY_WIDTH), LayoutParams.MATCH_PARENT))
      // Whatever the fixed keys leave over, so a long language name can never push one out.
      addView(LinearLayout(context).apply {
        addView(activity, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = dp(KEY_GAP) })
        addView(languageChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(ready, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
      }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(KEY_GAP) })
      addView(undoKey, key(KEY_WIDTH))
      addView(backspaceKey, key(KEY_WIDTH))
      addView(enterKey, key(KEY_WIDTH))
      addView(micKey, key(MIC_WIDTH))
    }
    messageRow.apply {
      gravity = Gravity.CENTER_VERTICAL
      visibility = GONE
    }
    addView(FrameLayout(context).apply {
      addView(keyRow, fill())
      addView(messageRow, fill())
    }, LayoutParams(LayoutParams.MATCH_PARENT, dp(ROW_HEIGHT)))

    showUndo(false)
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
    val hearing = phase == Phase.LISTENING || phase == Phase.DETECTING

    keyboardKey.visible(!active)
    ready.visible(!active)
    backspaceKey.visible(!active)
    enterKey.visible(!active)
    if (active) showUndo(false)
    cancelKey.visible(active)
    activity.visible(active)

    waveform.setLive(hearing)
    waveform.visible(hearing)
    progress.visible(active && !hearing)
    val label = context.getString(
      when (phase) {
        Phase.IDLE -> R.string.td_status_idle
        Phase.PREPARING -> R.string.td_status_preparing
        Phase.LISTENING -> R.string.td_status_listening
        Phase.DETECTING -> R.string.td_status_detecting
        Phase.FINISHING -> R.string.td_status_finishing
      }
    )
    progress.text = label
    activity.contentDescription = label

    micIcon.setImageDrawable(
      tinted(if (stoppable) R.drawable.td_stop else R.drawable.td_mic, theme.onAccent)
    )
    micKey.contentDescription =
      context.getString(if (stoppable) R.string.td_cd_stop else R.string.td_cd_start)
    micKey.alpha = if (phase == Phase.FINISHING) 0.6f else 1f
    showKeys()
  }

  /** Shows [message] in place of the keys for a moment; a tap brings the keys back at once. */
  fun showMessage(message: String, isError: Boolean = false) {
    showInsteadOfKeys(message, if (isError) theme.danger else theme.text)
    messageRow.getChildAt(1).tap { showKeys() }
    messageRow.addView(iconKey(icon(R.drawable.td_mic, theme.onAccent), R.string.td_cd_start, theme.accent, 24).apply {
      tap { actions.onMic() }
    }, key(MIC_WIDTH))
    postDelayed(clearMessage, if (isError) ERROR_MS else MESSAGE_MS)
  }

  fun showLevel(level: Float) = waveform.pushLevel(level)

  fun showLanguage(label: String) {
    languageLabel.text = label
    languageChip.contentDescription = context.getString(R.string.td_cd_language, label)
  }

  fun showUndo(visible: Boolean) {
    undoKey.visible(visible)
    ready.text = if (visible) "" else context.getString(R.string.td_status_idle)
  }

  fun showEnterKey(key: EnterKey) {
    enterIcon.setImageDrawable(tinted(key.icon, theme.text))
    enterKey.contentDescription = context.getString(key.label)
  }

  /** Replaces the keys with what is missing and one button; `null` brings the keys back. */
  fun showNotice(next: Notice?) {
    // Apps often restart input while we type; that must not hide a message being shown.
    if (next == null && notice == null) return
    notice = next
    showKeys()
  }

  /** Back to the normal row: the keys, or the setup notice if something is missing. */
  private fun showKeys() {
    removeCallbacks(clearMessage)
    val next = notice
    if (next == null) {
      messageRow.visible(false)
      messageRow.removeAllViews()
      keyRow.visible(true)
      return
    }
    closeLanguages()
    showInsteadOfKeys(context.getString(next.title), theme.text)
    messageRow.addView(text(14f, theme.onAccent, bold = true).apply {
      setText(next.action)
      gravity = Gravity.CENTER
      maxLines = 2
      setPadding(dp(14), 0, dp(14), 0)
      background = keyBackground(theme.accent)
      tap { next.onAction() }
    }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply { marginStart = dp(KEY_GAP) })
  }

  private fun showInsteadOfKeys(message: String, color: Int) {
    removeCallbacks(clearMessage)
    messageRow.removeAllViews()
    messageRow.addView(iconKey(icon(R.drawable.td_keyboard, theme.text), R.string.td_cd_keyboard).apply {
      tap { actions.onSwitchKeyboard() }
      setOnLongClickListener {
        actions.onPickKeyboard()
        true
      }
    }, LayoutParams(dp(KEY_WIDTH), LayoutParams.MATCH_PARENT))
    messageRow.addView(TextView(context).apply {
      setTextColor(color)
      gravity = Gravity.CENTER_VERTICAL
      maxLines = 3
      ellipsize = TextUtils.TruncateAt.END
      accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
      // The row cannot grow, so longer messages and larger font settings get smaller letters.
      TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
      text = message
    }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(10) })
    messageRow.visible(true)
    keyRow.visibility = INVISIBLE
  }

  fun openLanguages(options: List<LanguageOption>, onAdd: () -> Unit) {
    languageList.removeAllViews()
    var selected: View? = null
    for (option in options) {
      val pill = pill(option.label, option.selected).apply { tap { option.onSelect() } }
      if (option.selected) selected = pill
      languageList.addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
        marginEnd = dp(KEY_GAP)
      })
    }
    languageList.addView(
      pill(context.getString(R.string.td_lang_add), selected = false).apply {
        contentDescription = context.getString(R.string.td_cd_add_language)
        tap { onAdd() }
      },
      LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)
    )
    languageRow.visible(true)
    languageScroll.post { languageScroll.scrollTo((selected?.left ?: 0) - dp(40), 0) }
  }

  fun closeLanguages() = languageRow.visible(false)

  private fun pill(label: String, selected: Boolean): TextView =
    text(14f, if (selected) theme.onAccent else theme.text, bold = selected).apply {
      text = label
      gravity = Gravity.CENTER
      maxLines = 1
      isSelected = selected
      setPadding(dp(16), 0, dp(16), 0)
      background = keyBackground(if (selected) theme.accent else theme.key)
    }

  private fun iconKey(icon: ImageView, description: Int, color: Int = theme.keyQuiet, size: Int = 22) =
    FrameLayout(context).apply {
      background = keyBackground(color)
      contentDescription = context.getString(description)
      addView(icon, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
    }

  private fun View.visible(show: Boolean) {
    visibility = if (show) VISIBLE else GONE
  }

  private fun tinted(drawable: Int, tint: Int) =
    context.getDrawable(drawable)?.mutate()?.apply { setTint(tint) }

  private fun icon(drawable: Int, tint: Int) = ImageView(context).apply {
    setImageDrawable(tinted(drawable, tint))
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  private fun text(sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    setTextColor(color)
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
  }

  private fun keyBackground(color: Int): RippleDrawable {
    val radius = dp(KEY_RADIUS).toFloat()
    val shape = GradientDrawable().apply {
      setColor(color)
      cornerRadius = radius
    }
    val mask = GradientDrawable().apply {
      setColor(-1)
      cornerRadius = radius
    }
    return RippleDrawable(ColorStateList.valueOf(theme.ripple), shape, mask)
  }

  private fun key(width: Int) = LayoutParams(dp(width), LayoutParams.MATCH_PARENT).apply {
    marginStart = dp(KEY_GAP)
  }

  private fun fill() = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

  private fun View.tap(action: () -> Unit) {
    setOnClickListener {
      actions.onKeyFeedback(it)
      action()
    }
  }

  /**
   * One action per tap (also from TalkBack), repeating while the key is held down. Swiping left
   * reports the number of steps to [onSwipe], and lifting the finger runs [action] only when
   * [onSwipe] actually selected text.
   */
  @SuppressLint("ClickableViewAccessibility")
  private fun View.repeatWhileHeld(onSwipe: (Int) -> Boolean, action: () -> Unit) {
    var repeated = false
    var swiped = false
    var hasSelection = false
    var steps = 0
    var downX = 0f
    val repeat = object : Runnable {
      override fun run() {
        repeated = true
        action()
        postDelayed(this, REPEAT_INTERVAL_MS)
      }
    }
    setOnClickListener {
      if (!repeated && !swiped) {
        actions.onKeyFeedback(it)
        action()
      }
    }
    setOnTouchListener { _, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          repeated = false
          swiped = false
          hasSelection = false
          steps = 0
          downX = event.x
          postDelayed(repeat, ViewConfiguration.getLongPressTimeout().toLong())
        }
        MotionEvent.ACTION_MOVE -> {
          val next = ((downX - event.x) / dp(SWIPE_STEP)).toInt().coerceAtLeast(0)
          if (!repeated && next != steps) {
            removeCallbacks(repeat)
            if (!swiped) {
              swiped = true
              parent?.requestDisallowInterceptTouchEvent(true)
              isPressed = false
            }
            steps = next
            val selected = onSwipe(next)
            if (selected || next == 0) {
              actions.onKeyFeedback(this)
            }
            hasSelection = selected
          }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          removeCallbacks(repeat)
          if (swiped) {
            parent?.requestDisallowInterceptTouchEvent(false)
          }
          if (hasSelection) {
            if (event.actionMasked == MotionEvent.ACTION_UP) action() else onSwipe(0)
          } else if (swiped) {
            onSwipe(0)
          }
          hasSelection = false
          if (swiped) return@setOnTouchListener true
        }
      }
      swiped
    }
  }

  private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

  private companion object {
    const val PADDING = 8
    const val ROW_HEIGHT = 48
    const val KEY_WIDTH = 44
    const val MIC_WIDTH = 60
    const val KEY_RADIUS = 12
    const val KEY_GAP = 6
    const val MESSAGE_MS = 3_000L
    const val ERROR_MS = 8_000L

    /** Height of the strip where Android draws its globe key and hide arrow. */
    const val SYSTEM_KEYS_HEIGHT = 48
    val SYSTEM_AREAS = WindowInsetsCompat.Type.navigationBars() or
      WindowInsetsCompat.Type.captionBar() or
      WindowInsetsCompat.Type.displayCutout()
    const val REPEAT_INTERVAL_MS = 55L
    const val SWIPE_STEP = 24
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
