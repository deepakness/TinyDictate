package expo.modules.tinyasr

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.tinyasr.engine.DictationListener
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.ModelManager
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TranscriptDelta
import java.util.concurrent.Executors

class TinyAsrExpoModule : Module() {
  private val downloadExecutor = Executors.newFixedThreadPool(2)

  /** The engine is shared with the voice keyboard, so only stop dictations started from here. */
  @Volatile
  private var ownsDictation = false

  private val context: Context
    get() = appContext.reactContext
      ?: throw IllegalStateException("React context is not available")

  private val engine: TinyAsrEngine
    get() = TinyAsrEngine.getInstance(context)

  override fun definition() = ModuleDefinition {
    Name("TinyAsrNative")

    Events(
      "onDictationStatus",
      "onDictationDelta",
      "onDictationFinalized",
      "onDictationAudioLevel",
      "onDictationError",
      "onModelDownloadProgress"
    )

    AsyncFunction("getEngineInfo") {
      val info = engine.getInfo()
      mapOf(
        "nativeLoaded" to info.nativeLoaded,
        "version" to info.version,
        "bigCores" to info.bigCores,
        "loadedPackFile" to info.loadedPackFile,
        "loadedLanguages" to info.loadedLanguages,
        "chunkMs" to info.chunkMs,
        "isListening" to info.isListening,
        "error" to info.error,
        "supportedAbis" to Build.SUPPORTED_ABIS.toList()
      )
    }

    AsyncFunction("getSetupStatus") {
      val ctx = context
      val micGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

      val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
      val pkg = ctx.packageName
      val enabledImes = imm.enabledInputMethodList
      val imeEnabled = enabledImes.any { it.packageName == pkg }

      val defaultIme = try {
        Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
      } catch (_: Throwable) {
        ""
      }
      val imeSelected = defaultIme.startsWith("$pkg/")

      val voiceRecognizer = try {
        Settings.Secure.getString(ctx.contentResolver, "voice_recognition_service") ?: ""
      } catch (_: Throwable) {
        ""
      }
      val recognitionServiceSelected = voiceRecognizer.startsWith("$pkg/")

      val extracted = engine.modelManager.ensureBundledAssetsExtracted()
      val settings = DictationSettings.load(ctx)

      mapOf(
        "micGranted" to micGranted,
        "imeEnabled" to imeEnabled,
        "imeSelected" to imeSelected,
        "recognitionServiceSelected" to recognitionServiceSelected,
        "hasVad" to engine.modelManager.hasVad(),
        "hasPara" to engine.modelManager.hasPara(),
        "hasLid" to engine.modelManager.hasLid(),
        "hasActivePack" to (
          if (settings.activeLanguage.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) {
            engine.modelManager.hasAnySpeechPack()
          } else {
            engine.modelManager.hasModel(settings.activePackFile)
          }
        ),
        "activePackFile" to settings.activePackFile,
        "activeLanguage" to settings.activeLanguage,
        "extractedAssets" to extracted
      )
    }

    Function("copyToClipboard") { text: String ->
      val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
      cm.setPrimaryClip(android.content.ClipData.newPlainText("TinyDictate", text))
      true
    }

    Function("openInputMethodSettings") {
      val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
        addFlags(
          Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
            Intent.FLAG_ACTIVITY_NO_HISTORY or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        )
      }
      context.startActivity(intent)
      true
    }

    Function("showInputMethodPicker") {
      val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
      imm.showInputMethodPicker()
      true
    }

    Function("openAppSettings") {
      context.startActivity(
        Intent(
          Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
          android.net.Uri.fromParts("package", context.packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
      true
    }

    Function("getDeviceLanguages") {
      val locales = context.resources.configuration.locales
      (0 until locales.size()).map { locales[it].toLanguageTag() }
    }

    Function("openVoiceInputSettings") {
      val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      try {
        context.startActivity(intent)
        true
      } catch (_: Throwable) {
        val fallback = Intent(Settings.ACTION_SETTINGS).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
        false
      }
    }

    AsyncFunction("getInstalledModels") {
      engine.modelManager.ensureBundledAssetsExtracted()
      engine.modelManager.listInstalledModels().map {
        mapOf(
          "fileName" to it.fileName,
          "sizeBytes" to it.sizeBytes,
          "path" to it.path
        )
      }
    }

    AsyncFunction("downloadModel") { fileName: String, url: String, expectedBytes: Double, promise: Promise ->
      val mgr = engine.modelManager
      downloadExecutor.execute {
        try {
          val info = mgr.downloadAndDecompress(
            fileName = fileName,
            urlString = url,
            expectedCompressedBytes = expectedBytes.toLong()
          ) { downloaded, total, progress ->
            sendEvent(
              "onModelDownloadProgress",
              mapOf(
                "fileName" to fileName,
                "downloadedBytes" to downloaded,
                "totalBytes" to total,
                "progress" to progress
              )
            )
          }
          promise.resolve(
            mapOf(
              "fileName" to info.fileName,
              "sizeBytes" to info.sizeBytes,
              "path" to info.path
            )
          )
        } catch (cancelled: ModelManager.DownloadCancelledException) {
          promise.reject("ERR_DOWNLOAD_CANCELLED", cancelled.message, cancelled)
        } catch (t: Throwable) {
          promise.reject("ERR_DOWNLOAD_FAILED", t.message ?: "Model download failed", t)
        }
      }
    }

    Function("cancelDownload") { fileName: String ->
      engine.modelManager.cancelDownload(fileName)
    }

    AsyncFunction("deleteModel") { fileName: String ->
      engine.unloadNow()
      engine.modelManager.deleteModel(fileName)
    }

    AsyncFunction("getSettings") {
      DictationSettings.load(context).toMap()
    }

    AsyncFunction("updateSettings") { patch: Map<String, Any?> ->
      DictationSettings.update(context, patch).toMap()
    }

    AsyncFunction("warmUpModel") { packFile: String?, promise: Promise ->
      engine.warmUp(packFile) { result ->
        result.fold(
          onSuccess = { langs -> promise.resolve(langs) },
          onFailure = { err -> promise.reject("ERR_WARMUP", err.message ?: "Failed to load model", err) }
        )
      }
    }

    Function("unloadModel") {
      engine.unloadNow()
      true
    }

    Function("startSandboxDictation") { packFile: String?, language: String? ->
      ownsDictation = true
      engine.startDictation(
        listener = object : DictationListener {
          override fun onStatusChanged(status: String, detail: String?) {
            sendEvent(
              "onDictationStatus",
              mapOf("status" to status, "detail" to (detail ?: ""))
            )
            ownsDictation = status != "idle"
          }

          override fun onAudioLevel(level: Float) {
            sendEvent("onDictationAudioLevel", mapOf("level" to level.toDouble()))
          }

          override fun onDelta(delta: TranscriptDelta) {
            sendEvent(
              "onDictationDelta",
              mapOf(
                "newlyCommittedText" to delta.newlyCommittedText,
                "replacedAllCommittedText" to delta.replacedAllCommittedText,
                "currentPartialText" to delta.currentPartialText,
                "fullText" to delta.fullText,
                "endOfTurnDetected" to delta.endOfTurnDetected,
                "endOfTurnProbability" to delta.endOfTurnProbability
              )
            )
          }

          override fun onFinalized(fullText: String, reason: String) {
            sendEvent(
              "onDictationFinalized",
              mapOf("fullText" to fullText, "reason" to reason)
            )
          }

          override fun onError(message: String) {
            sendEvent("onDictationError", mapOf("message" to message))
          }
        },
        packFileOverride = packFile,
        languageOverride = language
      )
      true
    }

    Function("stopSandboxDictation") {
      if (ownsDictation) engine.stopDictation("sandbox_stop")
      true
    }

    Function("cancelSandboxDictation") {
      if (ownsDictation) engine.cancelDictation()
      true
    }

    OnDestroy {
      if (ownsDictation) engine.cancelDictation()
    }
  }
}
