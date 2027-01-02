package expo.modules.tinyasr

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import expo.modules.kotlin.Promise
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.tinyasr.bubble.FloatingButtonService
import expo.modules.tinyasr.engine.DictationListener
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.ModelManager
import expo.modules.tinyasr.engine.SherpaCatalogNative
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TranscriptDelta
import expo.modules.tinyasr.file.AudioFileDecoder
import expo.modules.tinyasr.file.FileTranscriber
import expo.modules.tinyasr.file.FileTranscriptSegment
import expo.modules.tinyasr.file.FileTranscriptionListener
import expo.modules.tinyasr.file.FileTranscriptionUpdate
import expo.modules.tinyasr.file.TranscriptInfo
import java.util.concurrent.Executors

class TinyAsrExpoModule : Module() {
  private val downloadExecutor = Executors.newFixedThreadPool(2)

  /** Opening an audio file must not wait for downloads to finish. */
  private val fileExecutor = Executors.newSingleThreadExecutor()

  /** The engine is shared with the voice keyboard, so only stop dictations started from here. */
  @Volatile
  private var ownsDictation = false

  @Volatile
  private var pendingAudioPickPromise: Promise? = null

  @Volatile
  private var pendingSharedAudioUri: String? = null

  private val context: Context
    get() = appContext.reactContext
      ?: throw IllegalStateException("React context is not available")

  private val engine: TinyAsrEngine
    get() = TinyAsrEngine.getInstance(context)

  private val fileTranscriber: FileTranscriber
    get() = FileTranscriber.getInstance(context)

  override fun definition() = ModuleDefinition {
    Name("TinyAsrNative")

    Events(
      "onDictationStatus",
      "onDictationDelta",
      "onDictationFinalized",
      "onDictationAudioLevel",
      "onDictationError",
      "onModelDownloadProgress",
      "onSherpaDownloadProgress",
      "onFileTranscriptionProgress",
      "onSharedAudioReceived"
    )

    OnActivityEntersForeground { fileTranscriber.appVisible = true }

    OnActivityEntersBackground { fileTranscriber.appVisible = false }

    OnNewIntent { intent ->
      val sharedUri = extractSharedAudioUri(intent)
      if (sharedUri != null) {
        pendingSharedAudioUri = sharedUri.toString()
        sendEvent("onSharedAudioReceived", mapOf("uri" to sharedUri.toString()))
      }
    }

    OnActivityResult { _, payload ->
      if (payload.requestCode != REQ_PICK_AUDIO) return@OnActivityResult
      val promise = pendingAudioPickPromise ?: return@OnActivityResult
      pendingAudioPickPromise = null

      if (payload.resultCode != Activity.RESULT_OK) {
        promise.resolve(null)
        return@OnActivityResult
      }
      val uri = payload.data?.data
      if (uri == null) {
        promise.resolve(null)
        return@OnActivityResult
      }
      try {
        context.contentResolver.takePersistableUriPermission(
          uri,
          Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
      } catch (_: Throwable) {
      }
      fileExecutor.execute {
        try {
          val meta = AudioFileDecoder.inspect(context, uri)
          promise.resolve(
            mapOf(
              "uri" to meta.uri,
              "displayName" to meta.displayName,
              "sizeBytes" to meta.sizeBytes,
              "durationSeconds" to meta.durationSeconds,
              "mimeType" to meta.mimeType
            )
          )
        } catch (t: Throwable) {
          promise.reject("ERR_INSPECT_AUDIO", t.message ?: "Could not read audio file", t)
        }
      }
    }

    AsyncFunction("getEngineInfo") {
      val info = engine.getInfo()
      mapOf(
        "nativeLoaded" to info.nativeLoaded,
        "version" to info.version,
        "bigCores" to info.bigCores,
        "deviceRamGb" to info.deviceRamGb,
        "activeEngine" to info.activeEngine,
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
      val hasActiveSherpa = SherpaCatalogNative.find(settings.activeEngine)?.let {
        engine.modelManager.hasSherpaModel(it.id)
      } == true

      mapOf(
        "micGranted" to micGranted,
        "imeEnabled" to imeEnabled,
        "imeSelected" to imeSelected,
        "recognitionServiceSelected" to recognitionServiceSelected,
        "floatingButton" to when {
          !FloatingButtonService.isAvailable(ctx) -> "unavailable"
          FloatingButtonService.isOn(ctx) -> "on"
          else -> "off"
        },
        "hasVad" to engine.modelManager.hasVad(),
        "hasPara" to engine.modelManager.hasPara(),
        "hasLid" to engine.modelManager.hasLid(),
        "hasActivePack" to (
          hasActiveSherpa || (
            if (settings.activeLanguage.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) {
              engine.modelManager.hasAnySpeechPack()
            } else {
              engine.modelManager.hasModel(settings.activePackFile)
            }
          )
        ),
        "activePackFile" to settings.activePackFile,
        "activeLanguage" to settings.activeLanguage,
        "activeEngine" to settings.activeEngine,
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

    Function("openFloatingButtonSettings") {
      val service = FloatingButtonService.component(context).flattenToString()
      context.startActivity(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          // Scrolls to TinyDictate in the list, on phones that support it.
          putExtra(":settings:fragment_args_key", service)
          putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) })
        }
      )
      true
    }

    Function("turnOffFloatingButton") {
      FloatingButtonService.turnOff()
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
          Uri.fromParts("package", context.packageName, null)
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
          "path" to it.path,
          "outdated" to it.outdated
        )
      }
    }

    AsyncFunction("getInstalledSherpaModels") {
      engine.modelManager.listInstalledSherpaModels().map {
        mapOf(
          "fileName" to it.fileName,
          "sizeBytes" to it.sizeBytes,
          "path" to it.path
        )
      }
    }

    AsyncFunction("getPartialSherpaModels") {
      engine.modelManager.listPartialSherpaModels().map {
        mapOf(
          "fileName" to it.fileName,
          "sizeBytes" to it.sizeBytes,
          "path" to it.path
        )
      }
    }

    AsyncFunction("downloadModel") { fileName: String, expectedBytes: Double, promise: Promise ->
      val mgr = engine.modelManager
      downloadExecutor.execute {
        try {
          val info = mgr.downloadAndDecompress(
            fileName = fileName,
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

    AsyncFunction("checkModel") { fileName: String, promise: Promise ->
      engine.checkPack(fileName) { promise.resolve(it) }
    }

    Function("cancelDownload") { fileName: String ->
      engine.modelManager.cancelDownload(fileName)
    }

    AsyncFunction("deleteModel") { fileName: String ->
      engine.unloadNow()
      engine.modelManager.deleteModel(fileName)
    }

    AsyncFunction("downloadSherpaModel") { modelId: String, promise: Promise ->
      val mgr = engine.modelManager
      downloadExecutor.execute {
        try {
          val info = mgr.downloadSherpaModel(modelId) { downloaded, total, progress ->
            sendEvent(
              "onSherpaDownloadProgress",
              mapOf(
                "modelId" to modelId,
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

    Function("cancelSherpaDownload") { modelId: String ->
      engine.modelManager.cancelSherpaDownload(modelId)
    }

    AsyncFunction("deleteSherpaModel") { modelId: String ->
      engine.unloadNow()
      engine.modelManager.deleteSherpaModel(modelId)
    }

    AsyncFunction("getSettings") {
      DictationSettings.load(context).toMap()
    }

    AsyncFunction("updateSettings") { patch: Map<String, Any?> ->
      DictationSettings.update(context, patch).toMap().also {
        if ("floatingButtonAgreed" in patch) FloatingButtonService.onAgreementChanged()
      }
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

    AsyncFunction("pickAudioFile") { promise: Promise ->
      val activity = appContext.currentActivity
      if (activity == null) {
        promise.reject("ERR_NO_ACTIVITY", "No active screen available to pick an audio file.", null)
        return@AsyncFunction
      }
      pendingAudioPickPromise?.resolve(null)
      pendingAudioPickPromise = promise
      val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(
          Intent.EXTRA_MIME_TYPES,
          arrayOf("audio/*", "application/ogg", "video/mp4", "video/webm", "video/x-matroska")
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
      try {
        activity.startActivityForResult(intent, REQ_PICK_AUDIO)
      } catch (t: Throwable) {
        pendingAudioPickPromise = null
        promise.reject("ERR_PICK_AUDIO", t.message ?: "Could not open file picker.", t)
      }
    }

    AsyncFunction("inspectAudioFile") { uriString: String, promise: Promise ->
      fileExecutor.execute {
        try {
          val meta = AudioFileDecoder.inspect(context, Uri.parse(uriString))
          promise.resolve(
            mapOf(
              "uri" to meta.uri,
              "displayName" to meta.displayName,
              "sizeBytes" to meta.sizeBytes,
              "durationSeconds" to meta.durationSeconds,
              "mimeType" to meta.mimeType
            )
          )
        } catch (t: Throwable) {
          promise.reject("ERR_INSPECT_AUDIO", t.message ?: "Could not read audio file.", t)
        }
      }
    }

    Function("consumePendingSharedAudio") {
      val cached = pendingSharedAudioUri
      if (cached != null) {
        pendingSharedAudioUri = null
        return@Function cached
      }
      val intent = appContext.currentActivity?.intent
      val fromIntent = extractSharedAudioUri(intent)
      if (fromIntent != null) {
        // Clear so rotating or returning to the screen does not re-trigger the same share
        intent?.action = Intent.ACTION_MAIN
        return@Function fromIntent.toString()
      }
      null
    }

    Function("getFileTranscriptionState") {
      val snap = fileTranscriber.getLatestSnapshot() ?: return@Function null
      mapOf(
        "jobId" to snap.jobId,
        "state" to snap.state,
        "uri" to snap.uri,
        "fileName" to snap.fileName,
        "sizeBytes" to snap.sizeBytes,
        "progress" to snap.progress,
        "decodedSeconds" to snap.decodedSeconds,
        "totalSeconds" to snap.totalSeconds,
        "etaSeconds" to snap.etaSeconds,
        "speedX" to snap.speedX,
        "wordsPerSecond" to snap.wordsPerSecond,
        "wordCount" to snap.wordCount,
        "detectedLanguage" to snap.detectedLanguage,
        "engineUsed" to snap.engineUsed,
        "error" to (snap.error ?: ""),
        "segments" to snap.segments.map(::segmentMap)
      )
    }

    Function("clearFileTranscriptionState") {
      fileTranscriber.clearLatestSnapshot()
    }

    Function("startFileTranscription") { uriString: String, engineId: String?, language: String?, packFile: String? ->
      fileTranscriber.appVisible = true
      fileTranscriber.start(
        uriString = uriString,
        engineIdOverride = engineId,
        languageOverride = language,
        packFileOverride = packFile,
        listener = object : FileTranscriptionListener {
          override fun onUpdate(update: FileTranscriptionUpdate) {
            sendEvent(
              "onFileTranscriptionProgress",
              mapOf(
                "jobId" to update.jobId,
                "state" to update.state,
                "saved" to update.saved,
                "uri" to update.uri,
                "fileName" to update.fileName,
                "sizeBytes" to update.sizeBytes,
                "progress" to update.progress,
                "decodedSeconds" to update.decodedSeconds,
                "totalSeconds" to update.totalSeconds,
                "etaSeconds" to update.etaSeconds,
                "speedX" to update.speedX,
                "wordsPerSecond" to update.wordsPerSecond,
                "wordCount" to update.wordCount,
                "detectedLanguage" to update.detectedLanguage,
                "engineUsed" to update.engineUsed,
                "totalSegments" to update.totalSegments,
                "error" to (update.error ?: ""),
                "newSegments" to update.newSegments.map(::segmentMap)
              )
            )
          }
        }
      )
    }

    Function("cancelFileTranscription") { discardText: Boolean ->
      fileTranscriber.cancel(discardText)
      true
    }

    AsyncFunction("listTranscripts") {
      fileTranscriber.transcripts.list().map(::transcriptMap)
    }

    AsyncFunction("getTranscript") { id: String ->
      val store = fileTranscriber.transcripts
      store.find(id)?.let { info ->
        transcriptMap(info) + ("segments" to store.segments(id).map(::segmentMap))
      }
    }

    AsyncFunction("deleteTranscript") { id: String ->
      fileTranscriber.transcripts.delete(id)
    }

    OnDestroy {
      if (ownsDictation) engine.cancelDictation()
    }
  }

  private fun segmentMap(segment: FileTranscriptSegment): Map<String, Any> = mapOf(
    "start" to segment.start,
    "end" to segment.end,
    "text" to segment.text,
    "language" to segment.language
  )

  private fun transcriptMap(info: TranscriptInfo): Map<String, Any> = mapOf(
    "id" to info.id,
    "fileName" to info.fileName,
    "createdAt" to info.createdAt.toDouble(),
    "durationSeconds" to info.durationSeconds,
    "languages" to info.languages,
    "engineUsed" to info.engineUsed,
    "complete" to info.complete
  )

  private fun extractSharedAudioUri(intent: Intent?): Uri? {
    if (intent == null) return null
    if (intent.action == Intent.ACTION_SEND) {
      val type = intent.type ?: ""
      if (type.startsWith("audio/") || type == "application/ogg" || type.startsWith("video/")) {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
          @Suppress("DEPRECATION")
          intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
      }
    }
    return null
  }

  companion object {
    private const val REQ_PICK_AUDIO = 42071
  }
}
