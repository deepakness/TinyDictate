package expo.modules.tinyasr.ime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import expo.modules.tinyasr.R
import expo.modules.tinyasr.engine.DictationListener
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.LanguageChoice
import expo.modules.tinyasr.engine.ModelCatalogNative
import expo.modules.tinyasr.engine.SherpaCatalogNative
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TranscriptDelta

/**
 * TinyDictate's voice keyboard. Works in any app, whatever the user's everyday keyboard is: they
 * switch here with the keyboard/globe key, speak, and switch back.
 */
class TinyDictateImeService : InputMethodService(), VoiceKeyboardView.Actions {
  private val mainHandler = Handler(Looper.getMainLooper())
  private lateinit var engine: TinyAsrEngine

  private var keyboard: VoiceKeyboardView? = null
  private val editor = DictationEditor { currentInputConnection }

  private var phase = Phase.IDLE
  private var detectedLanguage: String? = null

  /** Identifies the running dictation. Events from any older one are ignored. */
  private var session = 0

  /** Runs once the last words are in the text field, e.g. "send" tapped while still speaking. */
  private var afterFinish: (() -> Unit)? = null

  override fun onCreate() {
    super.onCreate()
    engine = TinyAsrEngine.getInstance(applicationContext)
  }

  override fun onEvaluateFullscreenMode(): Boolean = false

  override fun onCreateInputView(): View = buildKeyboard()

  private fun buildKeyboard(): VoiceKeyboardView {
    val theme = KeyboardTheme.resolve(this)
    window?.window?.let { w ->
      @Suppress("DEPRECATION")
      w.navigationBarColor = theme.background
      WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightNavigationBars = !theme.isDark
    }
    return VoiceKeyboardView(this, theme, this).also { keyboard = it }
  }

  override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
    super.onStartInputView(info, restarting)
    if (restarting) {
      // Same field: apps do this while we type into it, so keep the dictation and its undo.
      keyboard?.showEnterKey(enterKeyFor(info))
      keyboard?.showUndo(phase == Phase.IDLE && editor.canUndo)
      refreshLanguage()
      refreshNotice()
      return
    }

    // Rebuilt on every appearance so theme changes made in the app show up right away.
    setInputView(buildKeyboard())
    editor.reset()
    keyboard?.showEnterKey(enterKeyFor(info))
    refreshLanguage()
    if (refreshNotice() && DictationSettings.load(this).autoStartListening && !isPasswordField(info)) {
      startListening()
    }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    // The view is recreated for the new orientation or theme, so close the dictation first.
    abandonSession()
    super.onConfigurationChanged(newConfig)
  }

  override fun onFinishInputView(finishingInput: Boolean) {
    abandonSession()
    super.onFinishInputView(finishingInput)
  }

  override fun onDestroy() {
    abandonSession()
    super.onDestroy()
  }

  // region Keys

  override fun onMic() {
    keyboard?.closeLanguages()
    when (phase) {
      Phase.IDLE -> startListening()
      Phase.PREPARING -> cancelListening()
      Phase.LISTENING, Phase.DETECTING -> finishListening()
      Phase.FINISHING -> Unit
    }
  }

  override fun onUndo() {
    val undone = editor.undo()
    keyboard?.showUndo(false)
    keyboard?.showStatus(
      getString(if (undone) R.string.td_status_undone else R.string.td_status_undo_failed)
    )
  }

  override fun onSpaceOrCancel() {
    if (phase != Phase.IDLE) {
      cancelListening()
      return
    }
    forgetDictation()
    currentInputConnection?.commitText(" ", 1)
  }

  override fun onBackspace() {
    if (phase != Phase.IDLE) {
      // Stop first, so words still being recognized cannot bring deleted text back.
      stopEngine()
      editor.dropUnconfirmed()
    }
    forgetDictation()
    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
  }

  override fun onEnter() = whenFinished {
    forgetDictation()
    if (!sendDefaultEditorAction(true)) {
      sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
    }
  }

  override fun onSwitchKeyboard() {
    // A second tap does not wait for the last words.
    if (phase == Phase.FINISHING) switchToPreviousKeyboard() else whenFinished(::switchToPreviousKeyboard)
  }

  override fun onPickKeyboard() {
    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
  }

  override fun onSettings() = openApp("settings")

  override fun onLanguage() {
    val view = keyboard ?: return
    if (view.isLanguagePanelOpen) {
      view.closeLanguages()
      return
    }
    val languages = enabledLanguages()
    if (languages.isEmpty()) {
      openApp("languages")
      return
    }
    val settings = DictationSettings.load(this)
    val auto = isAuto(settings)
    val options = mutableListOf<LanguageOption>()
    if (languages.size > 1 && engine.modelManager.hasLid()) {
      options += LanguageOption(getString(R.string.td_lang_auto_option), auto) {
        selectLanguage(mapOf("activeLanguage" to DictationSettings.LANG_AUTO))
      }
    }
    for (language in languages) {
      val selected = languages.size == 1 || (
        !auto && language.packFile == settings.activePackFile &&
          language.code.equals(settings.activeLanguage, ignoreCase = true)
        )
      options += LanguageOption(language.label, selected) {
        selectLanguage(
          mapOf("activePackFile" to language.packFile, "activeLanguage" to language.code)
        )
      }
    }
    options += LanguageOption(getString(R.string.td_lang_add), false) { openApp("languages") }
    view.openLanguages(options)
  }

  override fun onCycleLanguage() {
    val languages = enabledLanguages()
    if (languages.size <= 1) {
      onLanguage()
      return
    }
    val settings = DictationSettings.load(this)
    val auto = isAuto(settings)
    val hasAuto = engine.modelManager.hasLid()
    if (auto) {
      val first = languages.first()
      selectLanguage(mapOf("activePackFile" to first.packFile, "activeLanguage" to first.code))
      return
    }
    val idx = languages.indexOfFirst {
      it.packFile == settings.activePackFile && it.code.equals(settings.activeLanguage, ignoreCase = true)
    }
    val nextIdx = idx + 1
    if (nextIdx < languages.size) {
      val next = languages[nextIdx]
      selectLanguage(mapOf("activePackFile" to next.packFile, "activeLanguage" to next.code))
    } else if (hasAuto) {
      selectLanguage(mapOf("activeLanguage" to DictationSettings.LANG_AUTO))
    } else {
      val first = languages.first()
      selectLanguage(mapOf("activePackFile" to first.packFile, "activeLanguage" to first.code))
    }
  }

  override fun onKeyFeedback(view: View) {
    if (DictationSettings.load(this).hapticFeedback) {
      view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
  }

  // endregion

  // region Dictation

  private fun startListening() {
    if (!refreshNotice()) return
    val settings = DictationSettings.load(this)
    forgetDictation()
    detectedLanguage = null
    afterFinish = null
    refreshLanguage()
    setPhase(Phase.PREPARING)
    engine.startDictation(
      listener = SessionListener(++session),
      packFileOverride = settings.activePackFile,
      languageOverride = settings.activeLanguage,
      autoStopOnSilenceOverride = settings.autoStopOnSilence
    )
  }

  private fun finishListening() {
    setPhase(Phase.FINISHING)
    engine.stopDictation("user_stop")
  }

  /** Stops and removes everything this dictation wrote. */
  private fun cancelListening() {
    stopEngine()
    editor.undo()
  }

  /** The text field is going away: keep what is already written and ignore anything later. */
  private fun abandonSession() {
    if (phase == Phase.IDLE) return
    editor.finish()
    stopEngine()
  }

  private fun stopEngine() {
    session++
    afterFinish = null
    engine.cancelDictation()
    setPhase(Phase.IDLE)
  }

  /** Runs [action] now, or once the current dictation has been written out completely. */
  private fun whenFinished(action: () -> Unit) {
    if (phase == Phase.IDLE) {
      action()
      return
    }
    afterFinish = action
    if (phase != Phase.FINISHING) finishListening()
  }

  private fun onSessionEnded(completed: Boolean) {
    if (phase == Phase.IDLE) return
    session++
    editor.finish()
    setPhase(Phase.IDLE)
    keyboard?.showUndo(editor.canUndo)
    val next = afterFinish
    afterFinish = null
    if (next != null) {
      next()
    } else if (completed && editor.canUndo && DictationSettings.load(this).autoSwitchBack) {
      switchToPreviousKeyboard()
    }
  }

  private fun forgetDictation() {
    editor.reset()
    keyboard?.showUndo(false)
  }

  private fun setPhase(next: Phase) {
    phase = next
    keyboard?.showPhase(next)
  }

  /** Engine callbacks arrive on its own threads. */
  private inner class SessionListener(private val id: Int) : DictationListener {
    private fun onMain(block: () -> Unit) {
      mainHandler.post { if (id == session) block() }
    }

    override fun onStatusChanged(status: String, detail: String?) = onMain {
      when (status) {
        "loading" -> if (phase != Phase.FINISHING) setPhase(Phase.PREPARING)
        "detecting" -> if (phase != Phase.FINISHING) setPhase(Phase.DETECTING)
        "listening" -> {
          if (phase != Phase.FINISHING) setPhase(Phase.LISTENING)
          detectedLanguage = detail?.takeUnless { it.equals(DictationSettings.LANG_AUTO, true) }
          refreshLanguage()
        }
        "finalizing" -> setPhase(Phase.FINISHING)
        "idle" -> onSessionEnded(completed = false)
      }
    }

    override fun onAudioLevel(level: Float) = onMain { keyboard?.showLevel(level) }

    override fun onDelta(delta: TranscriptDelta) = onMain { editor.apply(delta) }

    override fun onFinalized(fullText: String, reason: String) = onMain {
      onSessionEnded(completed = true)
    }

    override fun onError(message: String) = onMain {
      afterFinish = null
      onSessionEnded(completed = false)
      keyboard?.showStatus(message, isError = true)
    }
  }

  // endregion

  // region Languages and setup

  private fun enabledLanguages(): List<LanguageChoice> = ModelCatalogNative.resolveAutoCandidates(
    installedPackFiles = engine.modelManager.listInstalledModels().map { it.fileName },
    preferredKeys = DictationSettings.load(this).preferredLanguages
  )

  private fun isAuto(settings: DictationSettings) =
    settings.activeLanguage.equals(DictationSettings.LANG_AUTO, ignoreCase = true)

  private fun selectLanguage(patch: Map<String, Any?>) {
    DictationSettings.update(this, patch)
    keyboard?.closeLanguages()
    detectedLanguage = null
    refreshLanguage()
    if (phase != Phase.IDLE) {
      // Keep what was said so far and continue in the new language.
      editor.finish()
      stopEngine()
      startListening()
    }
  }

  private fun refreshLanguage() {
    val settings = DictationSettings.load(this)
    val languages = enabledLanguages()
    val auto = isAuto(settings)
    val code = if (auto) detectedLanguage else settings.activeLanguage
    val name = languages.firstOrNull {
      it.code.equals(code, ignoreCase = true) && (auto || it.packFile == settings.activePackFile)
    }?.label ?: code?.let { ModelCatalogNative.labelFor(it) }

    keyboard?.showLanguage(
      when {
        languages.size == 1 -> languages.first().label
        !auto && name != null -> name
        name != null -> getString(R.string.td_lang_auto_detected, name)
        else -> getString(R.string.td_lang_auto)
      }
    )
  }

  /** Shows what is missing, if anything. Returns true when dictation can start. */
  private fun refreshNotice(): Boolean {
    val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED
    val models = engine.modelManager
    val settings = DictationSettings.load(this)
    val hasSherpaReady = SherpaCatalogNative.find(settings.activeEngine)?.let {
      models.hasSherpaModel(it.id)
    } == true
    val notice = when {
      (!models.hasAnySpeechPack() && !hasSherpaReady) || !models.hasVad() -> Notice(
        R.string.td_notice_model_title, R.string.td_notice_model_action
      ) { openApp("languages") }
      !micGranted -> Notice(
        R.string.td_notice_mic_title, R.string.td_notice_mic_action
      ) { openApp("onboarding?from=microphone") }
      else -> null
    }
    keyboard?.showNotice(notice)
    return notice == null
  }

  private fun openApp(route: String) {
    abandonSession()
    startActivity(
      Intent(Intent.ACTION_VIEW, Uri.parse("tinydictate:///$route")).apply {
        setPackage(packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    )
  }

  private fun switchToPreviousKeyboard() {
    val switched = try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        switchToPreviousInputMethod()
      } else {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val token = window?.window?.attributes?.token
        @Suppress("DEPRECATION")
        token != null && imm.switchToLastInputMethod(token)
      }
    } catch (_: Throwable) {
      false
    }
    if (!switched) onPickKeyboard()
  }

  // endregion

  private fun enterKeyFor(info: EditorInfo?): EnterKey {
    val options = info?.imeOptions ?: 0
    if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) {
      when (options and EditorInfo.IME_MASK_ACTION) {
        EditorInfo.IME_ACTION_SEND -> return EnterKey(R.drawable.td_send, R.string.td_cd_send)
        EditorInfo.IME_ACTION_SEARCH -> return EnterKey(R.drawable.td_search, R.string.td_cd_search)
        EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT ->
          return EnterKey(R.drawable.td_arrow_forward, R.string.td_cd_next)
        EditorInfo.IME_ACTION_DONE -> return EnterKey(R.drawable.td_check, R.string.td_cd_done)
      }
    }
    return EnterKey(R.drawable.td_enter, R.string.td_cd_enter)
  }

  private fun isPasswordField(info: EditorInfo?): Boolean {
    val type = info?.inputType ?: return false
    val variation = type and InputType.TYPE_MASK_VARIATION
    return when (type and InputType.TYPE_MASK_CLASS) {
      InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
        variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
      InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
      else -> false
    }
  }
}
