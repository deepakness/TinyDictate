package expo.modules.tinyasr.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import expo.modules.tinyasr.R
import expo.modules.tinyasr.engine.DictationListener
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TranscriptDelta
import expo.modules.tinyasr.ime.DictationEditor
import expo.modules.tinyasr.ime.FieldIdentity
import expo.modules.tinyasr.ime.MissingSetup
import expo.modules.tinyasr.ime.Phase
import expo.modules.tinyasr.ime.openTinyDictate
import expo.modules.tinyasr.ime.takesDictation

/**
 * A button over other apps that dictates into the selected text field, next to any keyboard.
 *
 * Android tells the service when a text field is selected and lets it write there, like a keyboard
 * does. It asks for nothing else: no events, and no access to what is on the screen.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class FloatingButtonService : AccessibilityService() {
  private val mainHandler = Handler(Looper.getMainLooper())
  private lateinit var engine: TinyAsrEngine
  private var button: FloatingButton? = null
  private var input: FieldWatcher? = null

  private val connection = AccessibilityConnection {
    input?.currentInputConnection?.let(::AccessibilityTextField)
  }
  private val editor = DictationEditor { connection }

  private var phase = Phase.IDLE

  private var selectedField: FieldIdentity? = null

  /** The person put the button away until they select a text field again. */
  private var hiddenHere = false

  /** Identifies the running dictation. Events from any older one are ignored. */
  private var session = 0

  private val keyboardChanged = object : ContentObserver(mainHandler) {
    override fun onChange(selfChange: Boolean) = update()
  }

  override fun onCreate() {
    super.onCreate()
    engine = TinyAsrEngine.getInstance(applicationContext)
  }

  override fun onServiceConnected() {
    if (button != null) return // Android calls this again when the service's settings change.
    button = FloatingButton(this, onTap = ::onTap, onHold = ::onHold)
    running = this
    contentResolver.registerContentObserver(
      Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, keyboardChanged
    )
    update()
  }

  override fun onCreateInputMethod(): InputMethod = FieldWatcher().also { input = it }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

  override fun onInterrupt() = Unit

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    button?.refresh(phase)
  }

  override fun onDestroy() {
    if (running === this) running = null
    contentResolver.unregisterContentObserver(keyboardChanged)
    abandonSession()
    button?.remove()
    button = null
    super.onDestroy()
  }

  private inner class FieldWatcher : InputMethod(this) {
    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
      super.onStartInput(attribute, restarting)
      val field = FieldIdentity(attribute)
      // Apps restart the same field while we type into it, so keep the dictation then.
      if (!restarting || field != selectedField) {
        selectedField = field
        // Unfinished words belong to the previous field, so they must not end up in this one.
        if (phase != Phase.IDLE) stopEngine()
        editor.reset()
        connection.reset()
        hiddenHere = false
      }
      update()
    }

    override fun onFinishInput() {
      abandonSession()
      button?.remove()
      super.onFinishInput()
    }
  }

  /** Shows the button when there is a field to dictate into, and removes it otherwise. */
  private fun update() {
    val overlay = button ?: return
    val field = input?.takeIf { it.currentInputStarted }?.currentInputEditorInfo
    val wanted = field != null && takesDictation(field.inputType) && !hiddenHere &&
      DictationSettings.load(this).floatingButtonAgreed && !isOwnKeyboardSelected()
    if (wanted) {
      overlay.show(phase)
    } else {
      abandonSession()
      overlay.hide()
    }
  }

  /** TinyDictate's keyboard has its own microphone button. */
  private fun isOwnKeyboardSelected(): Boolean =
    Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
      ?.startsWith("$packageName/") == true

  private fun onTap() {
    when (phase) {
      Phase.IDLE -> startListening()
      Phase.PREPARING -> cancelListening()
      Phase.LISTENING, Phase.DETECTING -> {
        setPhase(Phase.FINISHING)
        engine.stopDictation("user_stop")
      }
      Phase.FINISHING -> Unit
    }
  }

  private fun onHold() {
    if (phase != Phase.IDLE) {
      cancelListening()
      return
    }
    hiddenHere = true
    button?.hide()
    button?.showMessage(getString(R.string.td_button_hidden))
  }

  private fun startListening() {
    val missing = MissingSetup.find(this, engine.modelManager)
    if (missing != null) {
      button?.showMessage(getString(missing.title), isError = true)
      openTinyDictate(missing.route)
      return
    }
    val settings = DictationSettings.load(this)
    editor.reset()
    connection.reset()
    button?.showWords("")
    setPhase(Phase.PREPARING)
    val before = try {
      connection.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString()
    } catch (_: RuntimeException) {
      null // The app answered with something odd; the text only helps to guess the language.
    }
    engine.startDictation(
      listener = SessionListener(++session),
      packFileOverride = settings.activePackFile,
      languageOverride = settings.activeLanguage,
      autoStopOnSilenceOverride = settings.autoStopOnSilence,
      contextText = before,
      appPackage = input?.currentInputEditorInfo?.packageName
    )
  }

  /** Stops and removes everything this dictation wrote. */
  private fun cancelListening() {
    stopEngine()
    if (!editor.undo()) button?.showMessage(getString(R.string.td_status_undo_failed), isError = true)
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
    button?.showWords("")
    setPhase(Phase.IDLE)
  }

  private fun onSessionEnded() {
    if (phase == Phase.IDLE) return
    session++
    editor.finish()
    button?.showWords("")
    setPhase(Phase.IDLE)
  }

  private fun setPhase(next: Phase) {
    phase = next
    button?.showPhase(next)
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
        "listening" -> if (phase != Phase.FINISHING) setPhase(Phase.LISTENING)
        "finalizing" -> setPhase(Phase.FINISHING)
        "idle" -> onSessionEnded()
      }
    }

    override fun onAudioLevel(level: Float) = onMain { button?.showLevel(level) }

    override fun onDelta(delta: TranscriptDelta) = onMain {
      editor.apply(delta)
      button?.showWords(delta.currentPartialText)
    }

    override fun onFinalized(fullText: String, reason: String) = onMain { onSessionEnded() }

    override fun onError(message: String) = onMain {
      onSessionEnded()
      button?.showMessage(message, isError = true)
    }
  }

  companion object {
    private const val CONTEXT_CHARS = 240

    /** The service runs in the app's process. */
    @Volatile
    private var running: FloatingButtonService? = null

    fun component(context: Context) =
      ComponentName(context.packageName, "expo.modules.tinyasr.bubble.FloatingButtonService")

    /** False before Android 13, and in builds without the service. */
    fun isAvailable(context: Context): Boolean = try {
      context.packageManager.getServiceInfo(component(context), 0)
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    } catch (_: PackageManager.NameNotFoundException) {
      false
    }

    fun isOn(context: Context): Boolean =
      Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty()
        .split(':')
        .any { ComponentName.unflattenFromString(it) == component(context) }

    /** The person's answer in the app changed. */
    fun onAgreementChanged() {
      running?.let { service -> service.mainHandler.post { service.update() } }
    }

    /** Turns the service off in Android's settings too. Returns false when it was not running. */
    fun turnOff(): Boolean {
      val service = running ?: return false
      service.mainHandler.post { service.disableSelf() }
      return true
    }
  }
}
