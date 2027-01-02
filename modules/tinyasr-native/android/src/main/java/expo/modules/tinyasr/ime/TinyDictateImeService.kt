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
  private var lastTheme: KeyboardTheme? = null
  private var wordSwipe: WordSwipeSession? = null
  private val editor = DictationEditor { currentInputConnection }

  private var phase = Phase.IDLE
  private var detectedLanguage: String? = null

  /** Identifies the running dictation. Events from any older one are ignored. */
  private var session = 0

  override fun onCreate() {
    super.onCreate()
    engine = TinyAsrEngine.getInstance(applicationContext)
  }

  override fun onEvaluateFullscreenMode(): Boolean = false

  override fun onCreateInputView(): View = buildKeyboard()

  private fun applyNavBarTheme(theme: KeyboardTheme) {
    window?.window?.let { w ->
      @Suppress("DEPRECATION")
      w.navigationBarColor = theme.background
      WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightNavigationBars = !theme.isDark
    }
  }

  private fun buildKeyboard(theme: KeyboardTheme = KeyboardTheme.resolve(this)): VoiceKeyboardView {
    lastTheme = theme
    applyNavBarTheme(theme)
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

    // Reuse the existing keyboard view unless the resolved light/dark theme actually changed.
    val theme = KeyboardTheme.resolve(this)
    if (keyboard == null || lastTheme != theme) {
      setInputView(buildKeyboard(theme))
    } else {
      applyNavBarTheme(theme)
      keyboard?.closeLanguages()
      keyboard?.showUndo(false)
      keyboard?.showPhase(Phase.IDLE)
    }
    editor.reset()
    wordSwipe = null
    engine.clearRecentUtteranceAudio()
    keyboard?.showEnterKey(enterKeyFor(info))
    refreshLanguage()
    val ready = refreshNotice()
    if (ready && DictationSettings.load(this).autoStartListening && !isPasswordField(info)) {
      startListening()
    } else if (ready) {
      // Pre-warm the active speech pack and TinyLID so tapping the mic starts instantly.
      engine.warmUp()
    }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    // The view is recreated for the new orientation or theme, so close the dictation first.
    abandonSession()
    super.onConfigurationChanged(newConfig)
  }

  override fun onFinishInputView(finishingInput: Boolean) {
    wordSwipe = null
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
    keyboard?.showMessage(
      getString(if (undone) R.string.td_status_undone else R.string.td_status_undo_failed)
    )
  }

  override fun onCancel() {
    if (phase != Phase.IDLE) cancelListening()
  }

  override fun onBackspace() {
    wordSwipe = null
    forgetDictation()
    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
  }

  override fun onSelectWords(count: Int): Boolean {
    val ic = currentInputConnection ?: return false
    if (count <= 0) {
      val active = wordSwipe
      wordSwipe = null
      active?.select(ic, 0)
      return false
    }
    val active = wordSwipe ?: WordSwipeSession.start(ic)?.also { wordSwipe = it } ?: return false
    return active.select(ic, count)
  }

  override fun onEnter() {
    forgetDictation()
    if (!sendDefaultEditorAction(true)) {
      sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
    }
  }

  override fun onSwitchKeyboard() = switchToPreviousKeyboard()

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
    view.openLanguages(options, onAdd = { openApp("languages") })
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
    refreshLanguage()
    setPhase(Phase.PREPARING)
    val contextText = try {
      if (isPasswordField(currentInputEditorInfo)) null
      else currentInputConnection?.getTextBeforeCursor(240, 0)?.toString()
    } catch (_: Throwable) {
      null
    }
    val appPackage = currentInputEditorInfo?.packageName
    engine.startDictation(
      listener = SessionListener(++session),
      packFileOverride = settings.activePackFile,
      languageOverride = settings.activeLanguage,
      autoStopOnSilenceOverride = settings.autoStopOnSilence,
      contextText = contextText,
      appPackage = appPackage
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
    engine.cancelDictation()
    setPhase(Phase.IDLE)
  }

  private fun onSessionEnded(completed: Boolean) {
    if (phase == Phase.IDLE) return
    session++
    editor.finish()
    setPhase(Phase.IDLE)
    keyboard?.showUndo(editor.canUndo)
    if (completed && editor.canUndo && DictationSettings.load(this).autoSwitchBack) {
      switchToPreviousKeyboard()
    }
  }

  private fun forgetDictation() {
    editor.reset()
    wordSwipe = null
    engine.clearRecentUtteranceAudio()
    keyboard?.showUndo(false)
  }

  private fun setPhase(next: Phase) {
    phase = next
    keyboard?.showPhase(next)
    if (next == Phase.IDLE) {
      detectedLanguage = null // the next dictation starts from Auto again
      refreshLanguage()
    }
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
      onSessionEnded(completed = false)
      keyboard?.showMessage(message, isError = true)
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
    val previous = DictationSettings.load(this)
    val previousEffectiveLang = if (isAuto(previous)) previous.lastDetectedLanguage else previous.activeLanguage
    DictationSettings.update(this, patch)
    keyboard?.closeLanguages()
    detectedLanguage = null
    refreshLanguage()
    if (phase != Phase.IDLE) {
      // Keep what was said so far and continue in the new language.
      editor.finish()
      stopEngine()
      startListening()
      return
    }
    // One-tap re-transcribe: if the user just finished dictating and picks a different concrete
    // language, re-decode the buffered audio in that language and replace the text in place.
    val newPack = patch["activePackFile"] as? String
    val newLang = patch["activeLanguage"] as? String
    val sameLanguageAsLast = !newLang.isNullOrBlank() &&
      newLang.equals(previousEffectiveLang, ignoreCase = true) &&
      (isAuto(previous) || newPack == previous.activePackFile)
    if (!newPack.isNullOrBlank() &&
      !newLang.isNullOrBlank() &&
      !newLang.equals(DictationSettings.LANG_AUTO, ignoreCase = true) &&
      !sameLanguageAsLast &&
      editor.canUndo &&
      engine.hasRecentUtteranceAudio()
    ) {
      val currentSession = session
      val label = ModelCatalogNative.labelFor(newLang)
      keyboard?.showMessage(getString(R.string.td_status_retranscribing, label))
      engine.retranscribeLastUtterance(newPack, newLang) { result ->
        mainHandler.post {
          if (currentSession != session || phase != Phase.IDLE) return@post
          result.fold(
            onSuccess = { text ->
              if (text.isNotEmpty()) {
                editor.replaceLastDictation(text)
              }
              keyboard?.showPhase(Phase.IDLE)
              keyboard?.showUndo(editor.canUndo)
            },
            onFailure = { err ->
              keyboard?.showMessage(err.message ?: "Could not re-transcribe.", isError = true)
            }
          )
        }
      }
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
