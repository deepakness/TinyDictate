package expo.modules.tinyasr.recognition

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import expo.modules.tinyasr.engine.DictationListener
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.ModelCatalogNative
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TranscriptDelta

/**
 * Android system Speech RecognitionService powered by TinyASR.
 *
 * Allows third-party keyboards (HeliBoard, FUTO Keyboard, FlorisBoard, OpenBoard) and any app
 * invoking Android's SpeechRecognizer API to use TinyASR completely offline.
 */
class TinyDictateRecognitionService : RecognitionService() {
  private lateinit var engine: TinyAsrEngine
  @Volatile
  private var activeCallback: Callback? = null
  @Volatile
  private var speechStarted = false
  @Volatile
  private var readySent = false

  override fun onCreate() {
    super.onCreate()
    engine = TinyAsrEngine.getInstance(applicationContext)
  }

  override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      safeCall { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) }
      return
    }

    activeCallback = listener
    speechStarted = false
    readySent = false

    val settings = DictationSettings.load(this)
    val requestedLangRaw = recognizerIntent?.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)
    val installedPacks = engine.modelManager.listInstalledModels()
      .map { it.fileName }
      .filter { it.endsWith(".tzf") }

    val resolved = if (!requestedLangRaw.isNullOrBlank()) {
      ModelCatalogNative.findBestInstalledMatch(requestedLangRaw, installedPacks)
    } else {
      null
    }

    val packFile = resolved?.packFile ?: settings.activePackFile
    val langCode = resolved?.code ?: settings.activeLanguage

    engine.startDictation(
      listener = object : DictationListener {
        override fun onStatusChanged(status: String, detail: String?) {
          val cb = activeCallback ?: return
          if (status == "listening" && !readySent) {
            readySent = true
            safeCall { cb.readyForSpeech(Bundle.EMPTY) }
          }
        }

        override fun onAudioLevel(level: Float) {
          val cb = activeCallback ?: return
          // Clients draw their mic animation from Android's conventional -2..10 dB range.
          val rmsDb = -2f + 12f * level.coerceIn(0f, 1f)
          safeCall { cb.rmsChanged(rmsDb) }
        }

        override fun onDelta(delta: TranscriptDelta) {
          val cb = activeCallback ?: return
          val text = delta.fullText.trim()
          if (text.isNotEmpty() && !speechStarted) {
            speechStarted = true
            safeCall { cb.beginningOfSpeech() }
          }
          if (text.isNotEmpty()) {
            val bundle = Bundle().apply {
              putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
            }
            safeCall { cb.partialResults(bundle) }
          }
        }

        override fun onFinalized(fullText: String, reason: String) {
          val cb = activeCallback ?: return
          activeCallback = null
          if (speechStarted) {
            safeCall { cb.endOfSpeech() }
          }
          val trimmed = fullText.trim()
          if (trimmed.isEmpty()) {
            safeCall { cb.error(SpeechRecognizer.ERROR_NO_MATCH) }
          } else {
            val bundle = Bundle().apply {
              putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(trimmed))
              putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(0.95f))
            }
            safeCall { cb.results(bundle) }
          }
        }

        override fun onError(message: String) {
          val cb = activeCallback ?: return
          activeCallback = null
          Log.e(TAG, "RecognitionService error: $message")
          val code = if (message.contains("permission", ignoreCase = true)) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
          } else if (message.contains("microphone", ignoreCase = true)) {
            SpeechRecognizer.ERROR_AUDIO
          } else {
            SpeechRecognizer.ERROR_CLIENT
          }
          safeCall { cb.error(code) }
        }
      },
      packFileOverride = packFile,
      languageOverride = langCode,
      autoStopOnSilenceOverride = true,
      stopAfterSilenceMsOverride = 3_000L
    )
  }

  override fun onStopListening(listener: Callback) {
    if (activeCallback === listener) {
      engine.stopDictation("recognition_service_stop")
    }
  }

  override fun onCancel(listener: Callback) {
    if (activeCallback === listener) {
      activeCallback = null
      engine.cancelDictation()
    }
  }

  override fun onDestroy() {
    // The engine is shared: only stop it when the running dictation is ours.
    if (activeCallback != null) {
      activeCallback = null
      engine.cancelDictation()
    }
    super.onDestroy()
  }

  private inline fun safeCall(block: () -> Unit) {
    try {
      block()
    } catch (e: RemoteException) {
      Log.w(TAG, "RecognitionService callback remote error: ${e.message}")
    }
  }

  companion object {
    private const val TAG = "TinyDictateRecog"
  }
}
