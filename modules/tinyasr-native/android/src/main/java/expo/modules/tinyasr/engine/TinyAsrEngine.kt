package expo.modules.tinyasr.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.Vad
import java.util.LinkedHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

interface DictationListener {
  fun onStatusChanged(status: String, detail: String? = null)
  fun onAudioLevel(level: Float)
  fun onDelta(delta: TranscriptDelta)
  fun onFinalized(fullText: String, reason: String)
  fun onError(message: String)
}

data class EngineInfo(
  val nativeLoaded: Boolean,
  val version: Int,
  val bigCores: Int,
  val deviceRamGb: Int,
  val activeEngine: String,
  val loadedPackFile: String?,
  val loadedLanguages: List<String>,
  val chunkMs: Int,
  val isListening: booleanAlias,
  val error: String?
)

private typealias booleanAlias = Boolean

/**
 * Process-wide singleton managing:
 * - Native TinyASR packs (with a 2-pack LRU RAM cache on >=6 GB devices for instant language swaps)
 * - TinyLID auto-detection (VAD-gated initial detection with confidence gating, then
 *   [LiveLanguageTracker] follows the language while speaking)
 * - Sherpa-ONNX multi-model backend (Parakeet TDT v3, SenseVoice-Small, Moonshine v2, Canary,
 *   GigaAM v3, Whisper)
 * - Shared big-core execution thread for both live dictation and streaming audio file transcription.
 */
class TinyAsrEngine private constructor(context: Context) {
  private val appContext = context.applicationContext
  val modelManager = ModelManager(appContext)
  val sherpaBackend = SherpaOnnxBackend(modelManager)

  private val engineThread = HandlerThread("TinyAsrEngine").apply { start() }
  private val engineHandler = Handler(engineThread.looper)

  private var pinned = false
  private var bigCoreCount = 0

  private data class CachedTinyPack(
    val packFile: String,
    val ptr: Long,
    val languages: List<String>,
    val chunkMs: Int,
    var paraEnabled: Boolean
  )

  // LRU cache of loaded TinyASR packs (1 on <6 GB phones, 2 on >=6 GB phones)
  private val tinyPackCache = LinkedHashMap<String, CachedTinyPack>(4, 0.75f, true)
  private var activeTinyPack: CachedTinyPack? = null

  private var lidPtr: Long = 0L

  // Live TinyASR session state (exclusively accessed on engineThread)
  private var sessionPtr: Long = 0L
  private var activeSessionChoice: LanguageChoice? = null
  private var activeListener: DictationListener? = null
  private val assembler = TranscriptAssembler()
  private var speechSeenInSession = false
  private var autoStopEnabled = true
  private var stopAfterSilenceMs = PauseDetector.DEFAULT_STOP_AFTER_MS
  private var pauseDetector = PauseDetector(stopAfterSilenceMs)

  private class AutoDetectState(
    val candidates: List<LanguageChoice>,
    val candidateCsv: String,
    val settings: DictationSettings,
    val gate: SpeechGate,
    val bufferedChunks: ArrayList<FloatArray> = ArrayList(),
    var hasSpoken: Boolean = false,
    var silenceAfterSpeechChunks: Int = 0,
    var chunksSinceFirstSpeech: Int = 0,
    var nextCheckAtChunks: Int = AUTO_FIRST_CHECK_CHUNKS,
    var retrySpeechTargetSamples: Int = AutoDetectPolicy.INITIAL_TARGET_SPEECH_SAMPLES
  )

  /** Active Sherpa-ONNX VAD-segmented live dictation session. */
  private class SherpaLiveState(
    val spec: SherpaModelSpec,
    val languageHint: String,
    val vad: Vad,
    val pendingPcm: ArrayList<Float> = ArrayList(SherpaOnnxBackend.VAD_WINDOW_SIZE * 4),
    var sawSpeechInCurrentTurn: Boolean = false,
    var silentChunksSinceSpeech: Int = 0,
    var stopRequested: Boolean = false
  )

  private var autoDetectState: AutoDetectState? = null

  /** Set while auto-detect may still change the language of this dictation. */
  private var languageTracker: LiveLanguageTracker? = null
  private var sessionSettings: DictationSettings? = null

  /** Audio given to the current dictation so far. */
  private var sessionSamples = 0L
  private var lastPartialText = ""
  private var sherpaLiveState: SherpaLiveState? = null

  private val listening = AtomicBoolean(false)
  private val fileBusy = AtomicBoolean(false)
  // 600 chunks = 60 seconds of 100ms audio so slower Sherpa models (Whisper Small/Turbo, Parakeet)
  // never drop mid-dictation speech while decoding a 15s segment.
  private val audioQueue = ArrayBlockingQueue<FloatArray>(600)
  private var audioCapture: AudioCapture? = null

  private val idleUnloadRunnable = Runnable {
    if (!listening.get() && sessionPtr == 0L && autoDetectState == null && sherpaLiveState == null) {
      if (tinyPackCache.isNotEmpty() || lidPtr != 0L || sherpaBackend.loadedId() != null) {
        Log.i(TAG, "Unloading idle ASR/LID models to free RAM")
        unloadAllModelsLocked()
      }
    }
  }

  private val autoStopRunnable = Runnable {
    if (listening.get() && (sessionPtr != 0L || sherpaLiveState != null) && speechSeenInSession && autoStopEnabled) {
      Log.i(TAG, "No speech for a while; finalizing session")
      listening.set(false)
      stopAudioCapture()
      activeListener?.onStatusChanged("finalizing", "End of speech detected")
      drainAudioQueueLocked(allowAutoStop = false)
      closeActiveLiveSessionLocked(notifyFinish = true, reason = "end_of_turn")
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  /** The microphone was on, but nobody said anything. */
  private val nothingSaidRunnable = Runnable {
    if (listening.get() && !speechSeenInSession && autoStopEnabled) {
      Log.i(TAG, "Nothing was said; stopping")
      listening.set(false)
      stopAudioCapture()
      audioQueue.clear()
      autoDetectState = null
      if (sessionPtr != 0L || sherpaLiveState != null) {
        closeActiveLiveSessionLocked(notifyFinish = true, reason = "no_speech")
      } else {
        val listener = activeListener
        activeListener = null
        listener?.onFinalized("", "no_speech")
        listener?.onStatusChanged("idle", null)
      }
      scheduleIdleUnloadLocked(DictationSettings.load(appContext).idleUnloadSeconds)
    }
  }

  private val drainAudioRunnable = Runnable {
    drainAudioQueueLocked()
  }

  fun getDeviceRamGb(): Int {
    return try {
      val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
      val mi = ActivityManager.MemoryInfo()
      am.getMemoryInfo(mi)
      DeviceMemory.gigabytes(if (Build.VERSION.SDK_INT >= 34) mi.advertisedMem else mi.totalMem)
    } catch (_: Throwable) {
      4
    }
  }

  private fun maxCachedTinyPacks(): Int = if (getDeviceRamGb() >= 6) 2 else 1

  fun postToEngineThread(block: () -> Unit) {
    engineHandler.post(block)
  }

  fun isLiveListening(): Boolean = listening.get()

  internal fun setFileBusy(busy: Boolean) {
    fileBusy.set(busy)
  }

  fun isFileTranscribing(): Boolean = fileBusy.get()

  fun getInfo(): EngineInfo {
    val result = AtomicReference<EngineInfo>()
    val latch = CountDownLatch(1)
    engineHandler.post {
      val nativeOk = try {
        TinyAsrNative.ensureLoaded()
        true
      } catch (_: Throwable) {
        false
      }
      val ver = if (nativeOk) TinyAsrNative.nativeVersion() else 0
      val settings = DictationSettings.load(appContext)
      result.set(
        EngineInfo(
          nativeLoaded = nativeOk,
          version = ver,
          bigCores = bigCoreCount,
          deviceRamGb = getDeviceRamGb(),
          activeEngine = settings.activeEngine,
          loadedPackFile = sherpaBackend.loadedId() ?: activeTinyPack?.packFile,
          loadedLanguages = activeTinyPack?.languages ?: emptyList(),
          chunkMs = activeTinyPack?.chunkMs ?: 0,
          isListening = listening.get(),
          error = TinyAsrNative.getLoadError()
        )
      )
      latch.countDown()
    }
    latch.await(3, TimeUnit.SECONDS)
    val settings = DictationSettings.load(appContext)
    return result.get() ?: EngineInfo(
      nativeLoaded = TinyAsrNative.isLoaded(),
      version = 0,
      bigCores = bigCoreCount,
      deviceRamGb = getDeviceRamGb(),
      activeEngine = settings.activeEngine,
      loadedPackFile = sherpaBackend.loadedId() ?: activeTinyPack?.packFile,
      loadedLanguages = activeTinyPack?.languages ?: emptyList(),
      chunkMs = activeTinyPack?.chunkMs ?: 0,
      isListening = listening.get(),
      error = TinyAsrNative.getLoadError()
    )
  }

  fun warmUp(packFile: String? = null, onComplete: ((Result<List<String>>) -> Unit)? = null) {
    engineHandler.post {
      try {
        val settings = DictationSettings.load(appContext)
        val sherpaSpec = SherpaCatalogNative.find(settings.activeEngine)
        if (sherpaSpec != null && modelManager.hasSherpaModel(sherpaSpec.id)) {
          ensurePinnedLocked()
          val threads = tinyThreads()
          sherpaBackend.ensureLoaded(sherpaSpec, settings.activeLanguage, threads)
          scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
          onComplete?.invoke(Result.success(sherpaSpec.languages))
        } else {
          val targetPack = packFile ?: settings.activePackFile
          val cached = ensureTinyPackLoadedLocked(targetPack, settings.enableParagraphs)
          scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
          onComplete?.invoke(Result.success(cached.languages))
        }
      } catch (t: Throwable) {
        Log.e(TAG, "warmUp failed", t)
        onComplete?.invoke(Result.failure(t))
      }
    }
  }

  fun unloadNow() {
    engineHandler.post {
      if (!listening.get() && sessionPtr == 0L && autoDetectState == null && sherpaLiveState == null) {
        unloadAllModelsLocked()
      }
    }
  }

  fun startDictation(
    listener: DictationListener,
    packFileOverride: String? = null,
    languageOverride: String? = null,
    autoStopOnSilenceOverride: Boolean? = null,
    stopAfterSilenceMsOverride: Long? = null,
    engineOverride: String? = null
  ) {
    // Fail fast before posting to engineThread so the voice keyboard never gets stuck on
    // "preparing" while a long audio file transcription occupies the engine thread.
    if (fileBusy.get()) {
      listener.onError("An audio file is being transcribed. Wait for it to finish or cancel it in TinyDictate.")
      listener.onStatusChanged("idle", null)
      return
    }

    stopAudioCapture()

    engineHandler.post {
      if (fileBusy.get()) {
        listener.onError("An audio file is being transcribed. Wait for it to finish or cancel it in TinyDictate.")
        listener.onStatusChanged("idle", null)
        return@post
      }
      engineHandler.removeCallbacks(idleUnloadRunnable)
      engineHandler.removeCallbacks(autoStopRunnable)
      engineHandler.removeCallbacks(nothingSaidRunnable)
      autoDetectState = null
      languageTracker = null
      if (sessionPtr != 0L || sherpaLiveState != null) {
        closeActiveLiveSessionLocked(notifyFinish = false, reason = "superseded")
      }

      val settings = DictationSettings.load(appContext)
      val requestedLang = (languageOverride ?: settings.activeLanguage).trim()
      val requestedEngine = (engineOverride ?: settings.activeEngine).trim()
      autoStopEnabled = autoStopOnSilenceOverride ?: settings.autoStopOnSilence
      stopAfterSilenceMs = stopAfterSilenceMsOverride ?: PauseDetector.DEFAULT_STOP_AFTER_MS
      pauseDetector = PauseDetector(stopAfterSilenceMs, SAMPLE_RATE)

      activeListener = listener
      assembler.reset()
      speechSeenInSession = false
      sessionSamples = 0L
      lastPartialText = ""
      audioQueue.clear()

      try {
        val sherpaSpec = SherpaCatalogNative.find(requestedEngine)
        val preferredCodes = settings.preferredLanguages.mapNotNull { key ->
          key.substringAfter(':', "").trim().takeIf { it.isNotEmpty() }
        }
        if (sherpaSpec != null &&
          modelManager.hasSherpaModel(sherpaSpec.id) &&
          SherpaCatalogNative.supportsRequest(sherpaSpec, requestedLang, preferredCodes)
        ) {
          startSherpaLiveSessionLocked(listener, sherpaSpec, requestedLang)
          return@post
        }

        // TinyASR path (default)
        val isAuto = requestedLang.equals(DictationSettings.LANG_AUTO, ignoreCase = true)
        val installedPacks = modelManager.listInstalledModels()
          .map { it.fileName }
          .filter { it.endsWith(".tzf") }
        if (installedPacks.isEmpty()) {
          throw IllegalStateException("No language packs downloaded yet. Open TinyDictate to download a language.")
        }

        if (isAuto) {
          val candidates = ModelCatalogNative.resolveAutoCandidates(
            installedPackFiles = installedPacks,
            preferredKeys = settings.preferredLanguages
          )
          if (candidates.isEmpty()) {
            throw IllegalStateException("No installed language packs found for auto-detection.")
          }

          if (candidates.size == 1 || !modelManager.hasLid()) {
            val direct = AutoDetectPolicy.fallbackCandidate(
              candidates,
              settings.lastDetectedLanguage,
              settings.activePackFile
            )
            startTinyConcreteSessionLocked(listener, direct, settings, midSwitchCandidates = null)
          } else {
            listener.onStatusChanged("loading", "Preparing auto-detect…")
            ensureLidLoadedLocked()
            val candidateCsv = candidates.map { it.code }.distinct().joinToString(",")
            autoDetectState = AutoDetectState(
              candidates = candidates,
              candidateCsv = candidateCsv,
              settings = settings,
              gate = SpeechGate { TinyAsrNative.nativeLidSpeechSamples(lidPtr, it, it.size) }
            )
            listening.set(true)
            startAudioCaptureLocked(listener, initialStatusDetail = DictationSettings.LANG_AUTO)
          }
        } else {
          val requestedPack = packFileOverride ?: settings.activePackFile
          val packFile = if (modelManager.hasModel(requestedPack)) {
            requestedPack
          } else {
            val match = ModelCatalogNative.findBestInstalledMatch(requestedLang, installedPacks)
            match?.packFile ?: installedPacks.first()
          }
          val choice = LanguageChoice(packFile, requestedLang, ModelCatalogNative.labelFor(requestedLang))
          startTinyConcreteSessionLocked(listener, choice, settings, midSwitchCandidates = null)
        }
      } catch (t: Throwable) {
        Log.e(TAG, "startDictation failed", t)
        failLocked(listener, t.message ?: "Failed to start dictation")
      }
    }
  }

  private fun startSherpaLiveSessionLocked(
    listener: DictationListener,
    spec: SherpaModelSpec,
    requestedLang: String
  ) {
    listener.onStatusChanged("loading", "Loading ${spec.name}…")
    unloadTinyPacksOnlyLocked()
    ensurePinnedLocked()
    val threads = tinyThreads()
    sherpaBackend.ensureLoaded(spec, requestedLang, threads)
    val vad = sherpaBackend.ensureVad(maxSpeechDurationSec = 15.0f, minSilenceDurationSec = 0.55f)
    vad.reset()

    sherpaLiveState = SherpaLiveState(
      spec = spec,
      languageHint = requestedLang,
      vad = vad
    )
    listening.set(true)
    val initialDetail = if (spec.builtInAutoDetect &&
      requestedLang.equals(DictationSettings.LANG_AUTO, ignoreCase = true)
    ) {
      DictationSettings.LANG_AUTO
    } else if (spec.languages.size == 1 && spec.languages[0] != "*") {
      spec.languages[0]
    } else {
      requestedLang
    }
    startAudioCaptureLocked(listener, initialStatusDetail = initialDetail)
  }

  private fun startTinyConcreteSessionLocked(
    listener: DictationListener,
    choice: LanguageChoice,
    settings: DictationSettings,
    midSwitchCandidates: List<LanguageChoice>?
  ) {
    sherpaBackend.unloadRecognizerOnly()
    if (!tinyPackCache.containsKey(choice.packFile)) {
      listener.onStatusChanged("loading", "Loading ${choice.label}…")
    }
    val pack = ensureTinyPackLoadedLocked(choice.packFile, settings.enableParagraphs)

    val resolvedLang = resolveLanguageForPack(pack, choice.code)
      ?: throw IllegalStateException(
        "Language '${choice.code}' is not in ${choice.packFile} (available: ${pack.languages.joinToString()})"
      )

    val ptr = TinyAsrNative.nativeSessionNew(
      pack.ptr,
      resolvedLang,
      settings.beamWidth,
      false
    )
    if (ptr == 0L) {
      throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
    }
    applyCustomWordsToSessionLocked(ptr, settings.customWords)

    sessionPtr = ptr
    activeSessionChoice = LanguageChoice(choice.packFile, resolvedLang, ModelCatalogNative.labelFor(resolvedLang))
    followLanguageLocked(settings, midSwitchCandidates)

    listening.set(true)
    startAudioCaptureLocked(listener, initialStatusDetail = resolvedLang)
  }

  private fun applyCustomWordsToSessionLocked(ptr: Long, customWords: String) {
    val cleaned = customWords.trim()
    if (cleaned.isNotEmpty()) {
      TinyAsrNative.nativeSessionSetContext(ptr, cleaned, null, null, 1.5f)
    }
  }

  private fun startAudioCaptureLocked(listener: DictationListener, initialStatusDetail: String) {
    val capture = AudioCapture(
      onChunk = { pcm, rms ->
        if (!listening.get()) return@AudioCapture
        listener.onAudioLevel(rms)
        if (!audioQueue.offer(pcm)) {
          audioQueue.poll()
          audioQueue.offer(pcm)
        }
        engineHandler.post(drainAudioRunnable)
      },
      onError = { errMsg ->
        Log.e(TAG, "AudioCapture error: $errMsg")
        engineHandler.post {
          if (listener === activeListener) failLocked(listener, errMsg)
        }
      }
    )
    audioCapture = capture
    capture.start()
    if (capture.isRunning()) {
      listener.onStatusChanged("listening", initialStatusDetail)
    }
  }

  fun stopDictation(reason: String = "user_stop") {
    val wasListening = listening.getAndSet(false)
    stopAudioCapture()
    if (!wasListening && fileBusy.get()) return
    engineHandler.post {
      engineHandler.removeCallbacks(autoStopRunnable)
      val pendingAuto = autoDetectState
      if (pendingAuto != null) {
        var chunk = audioQueue.poll()
        while (chunk != null) {
          pendingAuto.bufferedChunks.add(chunk)
          chunk = audioQueue.poll()
        }
        if (pendingAuto.bufferedChunks.size >= 4) {
          activeListener?.onStatusChanged("finalizing", "Identifying language…")
          try {
            runAutoDetectAndStartSessionLocked(pendingAuto, force = true)
          } catch (t: Throwable) {
            Log.e(TAG, "Forced auto-detect on stop failed", t)
            autoDetectState = null
            activeListener?.onError(t.message ?: "Language detection failed")
            activeListener?.onStatusChanged("idle", null)
            activeListener = null
          }
        } else {
          autoDetectState = null
          activeListener?.onFinalized("", reason)
          activeListener?.onStatusChanged("idle", null)
          activeListener = null
        }
      }

      if (sessionPtr != 0L || sherpaLiveState != null) {
        activeListener?.onStatusChanged("finalizing", "Refining transcript…")
        drainAudioQueueLocked(allowAutoStop = false)
        closeActiveLiveSessionLocked(notifyFinish = true, reason = reason)
      } else if (activeListener != null) {
        activeListener?.onStatusChanged("idle", null)
        activeListener = null
      }
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  fun cancelDictation() {
    val wasListening = listening.getAndSet(false)
    stopAudioCapture()
    if (!wasListening && fileBusy.get()) return
    engineHandler.post {
      engineHandler.removeCallbacks(autoStopRunnable)
      autoDetectState = null
      languageTracker = null
      audioQueue.clear()
      if (sessionPtr != 0L || sherpaLiveState != null) {
        closeActiveLiveSessionLocked(notifyFinish = false, reason = "cancelled")
      }
      activeListener?.onStatusChanged("idle", null)
      activeListener = null
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  /**
   * Synchronous full-context PCM transcription (runs on engineThread, awaits result).
   */
  fun transcribePcmBlocking(
    pcm: FloatArray,
    packFileOverride: String? = null,
    languageOverride: String? = null,
    beamOverride: Int? = null
  ): String {
    val resultRef = AtomicReference<Result<String>>()
    val latch = CountDownLatch(1)
    engineHandler.post {
      try {
        val settings = DictationSettings.load(appContext)
        val packFile = packFileOverride ?: settings.activePackFile
        val lang = languageOverride ?: settings.activeLanguage
        val beam = beamOverride ?: settings.beamWidth
        val pack = ensureTinyPackLoadedLocked(packFile, settings.enableParagraphs)
        val resolvedLang = resolveLanguageForPack(pack, lang)
          ?: throw IllegalStateException("Language '$lang' not supported by $packFile")
        val piecesJson = TinyAsrNative.nativeTranscribePcm(pack.ptr, resolvedLang, pcm, beam)
        val text = TranscriptAssembler.formatFilePiecesJson(piecesJson)
        scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
        resultRef.set(Result.success(text))
      } catch (t: Throwable) {
        resultRef.set(Result.failure(t))
      } finally {
        latch.countDown()
      }
    }
    if (!latch.await(120, TimeUnit.SECONDS)) {
      throw IllegalStateException("Timed out waiting for TinyASR transcription")
    }
    return resultRef.get().getOrThrow()
  }

  // Package-internal helpers for FileTranscriber running on engineThread
  internal fun ensureTinyPackForFileLocked(packFile: String, enableParagraphs: Boolean): Long {
    sherpaBackend.unloadRecognizerOnly()
    return ensureTinyPackLoadedLocked(packFile, enableParagraphs, maxCachedTinyPacksForFiles()).ptr
  }

  /** Whether loading [packFile] frees another loaded pack first. */
  internal fun fileTinyPackNeedsRoomLocked(packFile: String): Boolean =
    !tinyPackCache.containsKey(packFile) && tinyPackCache.size >= maxCachedTinyPacksForFiles()

  /** Recordings with two languages change between them at almost every sentence. */
  private fun maxCachedTinyPacksForFiles(): Int = if (getDeviceRamGb() >= 4) 2 else 1

  /** How many cores are fast enough to share the work on a recording. */
  internal fun fastCoreCount(): Int = try {
    TinyAsrNative.ensureLoaded()
    TinyAsrNative.nativeFastCoreCount()
  } catch (_: Throwable) {
    1
  }

  /** Undoes the single-threaded use of the packs while a file was transcribed in pieces. */
  internal fun restoreTinyPackThreadsLocked() {
    for (pack in tinyPackCache.values) TinyAsrNative.nativeSetThreads(pack.ptr, tinyThreads())
  }

  private fun tinyThreads(): Int = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2

  internal fun resolveLanguageForLoadedTinyPackLocked(packFile: String, requested: String): String {
    val pack = tinyPackCache[packFile]
      ?: throw IllegalStateException("Pack '$packFile' is not loaded")
    return resolveLanguageForPack(pack, requested)
      ?: throw IllegalStateException("Language '$requested' is not in $packFile")
  }

  internal fun ensureLidForFileLocked(): Long {
    ensureLidLoadedLocked()
    return lidPtr
  }

  internal fun ensureSherpaForFileLocked(spec: SherpaModelSpec, languageHint: String) {
    unloadTinyPacksOnlyLocked()
    ensurePinnedLocked()
    val threads = tinyThreads()
    sherpaBackend.ensureLoaded(spec, languageHint, threads)
  }

  internal fun scheduleIdleUnloadFromFileLocked() {
    scheduleIdleUnloadLocked(DictationSettings.load(appContext).idleUnloadSeconds)
  }

  private fun stopAudioCapture() {
    val cap = audioCapture
    audioCapture = null
    cap?.stop()
  }

  private fun drainAudioQueueLocked(allowAutoStop: Boolean = true) {
    // 1. Sherpa-ONNX VAD-segmented live streaming
    val sherpa = sherpaLiveState
    if (sherpa != null) {
      var chunk = audioQueue.poll()
      while (chunk != null && sherpaLiveState != null) {
        pushChunkToSherpaLocked(sherpa, chunk, allowAutoStop)
        chunk = audioQueue.poll()
      }
      return
    }

    // 2. Waiting for initial TinyLID auto-detection
    val autoState = autoDetectState
    if (autoState != null) {
      var chunk = audioQueue.poll()
      while (chunk != null && autoDetectState != null) {
        val rms = computeRms(chunk)
        if (!autoState.hasSpoken) {
          pauseDetector.push(chunk, heardWords = false)
          autoState.bufferedChunks.add(chunk)
          if (autoState.bufferedChunks.size > SpeechGate.PREROLL_CHUNKS) {
            autoState.bufferedChunks.removeAt(0)
          }
          if (autoState.gate.hasStarted(autoState.bufferedChunks, rms)) {
            autoState.hasSpoken = true
            pauseDetector = PauseDetector(stopAfterSilenceMs, SAMPLE_RATE)
            engineHandler.removeCallbacks(nothingSaidRunnable)
            autoState.silenceAfterSpeechChunks = 0
            autoState.chunksSinceFirstSpeech = 1
            activeListener?.onStatusChanged("detecting", DictationSettings.LANG_AUTO)
          } else if (allowAutoStop && autoStopEnabled && pauseDetector.nothingSaid) {
            engineHandler.post(nothingSaidRunnable)
          }
        } else {
          autoState.bufferedChunks.add(chunk)
          autoState.chunksSinceFirstSpeech++
          if (autoState.gate.isLoud(rms)) {
            autoState.silenceAfterSpeechChunks = 0
          } else {
            autoState.silenceAfterSpeechChunks++
          }

          val readyByCadence = autoState.chunksSinceFirstSpeech >= autoState.nextCheckAtChunks
          val readyByShortPause =
            autoState.chunksSinceFirstSpeech >= AUTO_MIN_PAUSE_CHECK_CHUNKS &&
              autoState.silenceAfterSpeechChunks >= AUTO_PAUSE_TRIGGER_CHUNKS
          val readyByTimeout = autoState.chunksSinceFirstSpeech >= AUTO_MAX_WAIT_CHUNKS

          if (readyByCadence || readyByShortPause || readyByTimeout) {
            try {
              runAutoDetectAndStartSessionLocked(autoState, force = readyByTimeout)
              if (autoDetectState == null) break
            } catch (t: Throwable) {
              Log.e(TAG, "Auto-detect failed", t)
              activeListener?.let { failLocked(it, t.message ?: "Auto language detection failed") }
              return
            }
          }
        }
        chunk = audioQueue.poll()
      }
      if (autoDetectState != null) return
    }

    // 3. Normal live streaming into active TinyASR session (which also follows the language)
    val ptr = sessionPtr
    if (ptr == 0L) {
      audioQueue.clear()
      return
    }
    var chunk = audioQueue.poll()
    while (chunk != null && sessionPtr != 0L) {
      pushChunkToTinySessionLocked(chunk, allowAutoStop)
      chunk = audioQueue.poll()
    }
  }

  private fun pushChunkToSherpaLocked(state: SherpaLiveState, chunk: FloatArray, allowAutoStop: Boolean) {
    for (s in chunk) state.pendingPcm.add(s)

    while (state.pendingPcm.size >= SherpaOnnxBackend.VAD_WINDOW_SIZE) {
      val win = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE) { state.pendingPcm[it] }
      state.pendingPcm.subList(0, SherpaOnnxBackend.VAD_WINDOW_SIZE).clear()
      state.vad.acceptWaveform(win)
      if (state.vad.isSpeechDetected()) {
        state.sawSpeechInCurrentTurn = true
        state.silentChunksSinceSpeech = 0
        state.stopRequested = false
        engineHandler.removeCallbacks(autoStopRunnable)
      } else {
        state.silentChunksSinceSpeech++
      }

      while (!state.vad.empty()) {
        val seg = state.vad.front()
        state.vad.pop()
        decodeSherpaSegmentLocked(seg.samples)
      }
    }

    val silentMs = state.silentChunksSinceSpeech * SherpaOnnxBackend.VAD_WINDOW_SIZE * 1000L / SAMPLE_RATE
    if (allowAutoStop && autoStopEnabled && speechSeenInSession && !state.stopRequested &&
      silentMs >= stopAfterSilenceMs
    ) {
      state.stopRequested = true
      engineHandler.post(autoStopRunnable)
    } else if (allowAutoStop && autoStopEnabled && !speechSeenInSession &&
      silentMs >= stopAfterSilenceMs * PauseDetector.WORDLESS_FACTOR
    ) {
      engineHandler.post(nothingSaidRunnable)
    }
  }

  private fun decodeSherpaSegmentLocked(samples: FloatArray) {
    if (samples.size < 1_600) return
    val out = sherpaBackend.decodeSegment(samples)
    if (out.detectedLanguage != null) {
      activeListener?.onStatusChanged("listening", out.detectedLanguage)
    }
    if (out.text.isNotEmpty()) {
      speechSeenInSession = true
      val delta = assembler.appendExternalText(out.text)
      activeListener?.onDelta(delta)
    }
  }

  private fun runAutoDetectAndStartSessionLocked(state: AutoDetectState, force: Boolean) {
    val flat = flattenChunks(state.bufferedChunks)
    if (flat.isEmpty()) {
      if (force) autoDetectState = null
      return
    }

    // Use real Silero VAD inside TinyLID to measure actual speech duration (not ambient fan noise)
    val vadSpeechSamples = if (lidPtr != 0L) {
      TinyAsrNative.nativeLidSpeechSamples(lidPtr, flat, flat.size)
    } else {
      -1
    }
    val effectiveSpeechSamples = if (vadSpeechSamples >= 0) vadSpeechSamples else flat.size
    val pausedEnough = state.silenceAfterSpeechChunks >= AUTO_PAUSE_TRIGGER_CHUNKS &&
      effectiveSpeechSamples >= AutoDetectPolicy.INITIAL_MIN_SPEECH_SAMPLES_ON_PAUSE

    if (!force && effectiveSpeechSamples < state.retrySpeechTargetSamples && !pausedEnough) {
      state.nextCheckAtChunks = state.chunksSinceFirstSpeech + AUTO_RECHECK_STEP_CHUNKS
      return
    }

    val rawResult = if (lidPtr != 0L) {
      TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, state.candidateCsv)
    } else {
      null
    }
    val prediction = AutoDetectPolicy.parseRawResult(rawResult)
    val decision = AutoDetectPolicy.decideInitial(
      prediction = prediction,
      candidates = state.candidates,
      lastDetectedCode = state.settings.lastDetectedLanguage,
      activePackFile = state.settings.activePackFile,
      force = force
    )

    when (decision) {
      is AutoDetectPolicy.Decision.WaitForMoreSpeech -> {
        Log.d(
          TAG,
          "TinyLID uncertain (${prediction?.code}:${prediction?.probability}) at ${effectiveSpeechSamples / 16000f}s speech; waiting for more"
        )
        state.retrySpeechTargetSamples = effectiveSpeechSamples + AutoDetectPolicy.INITIAL_RETRY_STEP_SAMPLES
        state.nextCheckAtChunks = state.chunksSinceFirstSpeech + AUTO_RECHECK_STEP_CHUNKS
        return
      }

      is AutoDetectPolicy.Decision.Pick -> {
        val chosen = decision.choice
        Log.i(
          TAG,
          "TinyLID picked=${chosen.code} (p=${decision.probability}, confident=${decision.confident}) from [${state.candidateCsv}] (${effectiveSpeechSamples / 16000f}s speech)"
        )
        if (decision.confident) {
          DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to chosen.code))
        }
        val bufferedToReplay = ArrayList(state.bufferedChunks)
        val candidates = state.candidates
        val settings = state.settings
        autoDetectState = null

        openTinySessionLocked(chosen, settings, candidates)
        if (listening.get()) {
          activeListener?.onStatusChanged("listening", activeSessionChoice?.code ?: chosen.code)
        }
        for (c in bufferedToReplay) {
          if (sessionPtr == 0L) break
          pushChunkToTinySessionLocked(c, allowAutoStop = !force)
        }
      }
    }
  }

  private fun openTinySessionLocked(
    chosen: LanguageChoice,
    settings: DictationSettings,
    midSwitchCandidates: List<LanguageChoice>?
  ) {
    sherpaBackend.unloadRecognizerOnly()
    if (!tinyPackCache.containsKey(chosen.packFile)) {
      activeListener?.onStatusChanged("loading", "Loading ${chosen.label}…")
    }
    val pack = ensureTinyPackLoadedLocked(chosen.packFile, settings.enableParagraphs)
    val resolvedLang = resolveLanguageForPack(pack, chosen.code)
      ?: throw IllegalStateException("Language '${chosen.code}' is not in ${chosen.packFile}")

    val ptr = TinyAsrNative.nativeSessionNew(pack.ptr, resolvedLang, settings.beamWidth, false)
    if (ptr == 0L) {
      throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
    }
    applyCustomWordsToSessionLocked(ptr, settings.customWords)
    sessionPtr = ptr
    activeSessionChoice = LanguageChoice(chosen.packFile, resolvedLang, ModelCatalogNative.labelFor(resolvedLang))

    followLanguageLocked(settings, midSwitchCandidates)
  }

  /** Lets auto-detect change the language while speaking, when the user allows it. */
  private fun followLanguageLocked(settings: DictationSettings, candidates: List<LanguageChoice>?) {
    sessionSettings = settings
    languageTracker = if (candidates != null &&
      candidates.size > 1 &&
      settings.autoSwitchLanguageMidDictation &&
      lidPtr != 0L
    ) {
      LiveLanguageTracker(
        candidates = candidates,
        detect = { pcm, languages ->
          val csv = languages.map { it.code }.distinct().joinToString(",")
          AutoDetectPolicy.parseRawResult(TinyAsrNative.nativeLidDetect(lidPtr, pcm, pcm.size, csv))
        },
        speechSamples = { TinyAsrNative.nativeLidSpeechSamples(lidPtr, it, it.size) }
      )
    } else {
      null
    }
  }

  private fun pushChunkToTinySessionLocked(chunk: FloatArray, allowAutoStop: Boolean) {
    val heardWords = pushToSessionLocked(chunk)
    val silent = pauseDetector.push(chunk, heardWords)
    // Not taken back while it stays silent, or a phone that lags behind would keep putting it off.
    if (!silent) {
      engineHandler.removeCallbacks(autoStopRunnable)
    } else if (allowAutoStop && autoStopEnabled && speechSeenInSession) {
      engineHandler.post(autoStopRunnable)
    }
    if (allowAutoStop && autoStopEnabled && !speechSeenInSession && pauseDetector.nothingSaid) {
      engineHandler.post(nothingSaidRunnable)
    }
    val current = activeSessionChoice ?: return
    val switch = languageTracker?.push(chunk, current, assembler.wordCount()) ?: return
    switchLanguageLocked(current, switch)
  }

  /** Returns whether the words being spoken changed. */
  private fun pushToSessionLocked(chunk: FloatArray): Boolean {
    sessionSamples += chunk.size
    val json = TinyAsrNative.nativeSessionPush(sessionPtr, chunk, chunk.size)
    if (json.isEmpty() || json == "[]") return false

    val delta = assembler.applyEventsJson(json)
    if (assembler.hasAnyWords()) speechSeenInSession = true
    activeListener?.onDelta(delta)
    // Words that only become final are not new speech.
    val heardWords = delta.currentPartialText.isNotEmpty() && delta.currentPartialText != lastPartialText
    lastPartialText = delta.currentPartialText
    return heardWords
  }

  /** Redoes the audio since the language changed in the new language and continues from there. */
  private fun switchLanguageLocked(
    from: LanguageChoice,
    switch: LiveLanguageTracker.Switch
  ) {
    val settings = sessionSettings ?: return
    val startedAt = SystemClock.elapsedRealtime()
    try {
      // Freed first: loading another pack may evict the one this session still uses.
      val oldPtr = sessionPtr
      sessionPtr = 0L
      if (oldPtr != 0L) TinyAsrNative.nativeSessionFree(oldPtr)

      val pack = ensureTinyPackLoadedLocked(switch.choice.packFile, settings.enableParagraphs)
      val language = resolveLanguageForPack(pack, switch.choice.code)
        ?: throw IllegalStateException("Language '${switch.choice.code}' is not in ${switch.choice.packFile}")
      val ptr = TinyAsrNative.nativeSessionNew(pack.ptr, language, settings.beamWidth, false)
      if (ptr == 0L) throw IllegalStateException("Failed to create TinyASR session for '$language'")
      applyCustomWordsToSessionLocked(ptr, settings.customWords)
      sessionPtr = ptr
      activeSessionChoice = LanguageChoice(switch.choice.packFile, language, ModelCatalogNative.labelFor(language))
      DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to switch.choice.code))

      sessionSamples = switch.startSample
      activeListener?.onDelta(assembler.continueFrom(switch.startSample / SAMPLE_RATE.toDouble()))
      if (listening.get()) activeListener?.onStatusChanged("listening", language)
      for (chunk in switch.replay) pushToSessionLocked(chunk)
      Log.i(
        TAG,
        "Language switch ${from.code} -> ${switch.choice.code} (p=${switch.probability}), redid " +
          "${switch.replay.size * 100}ms in ${SystemClock.elapsedRealtime() - startedAt}ms"
      )
    } catch (t: Throwable) {
      Log.e(TAG, "Language switch failed", t)
      activeListener?.let { failLocked(it, t.message ?: "Could not switch the dictation language") }
    }
  }

  private fun failLocked(listener: DictationListener, message: String) {
    listening.set(false)
    stopAudioCapture()
    engineHandler.removeCallbacks(autoStopRunnable)
    autoDetectState = null
    languageTracker = null
    listener.onError(message)
    if (listener === activeListener) {
      closeActiveLiveSessionLocked(notifyFinish = false, reason = "error")
      scheduleIdleUnloadLocked(DictationSettings.load(appContext).idleUnloadSeconds)
    }
  }

  private fun closeActiveLiveSessionLocked(notifyFinish: Boolean, reason: String) {
    val listener = activeListener
    val sherpa = sherpaLiveState
    sherpaLiveState = null

    if (sherpa != null) {
      try {
        if (notifyFinish) {
          if (sherpa.pendingPcm.isNotEmpty()) {
            val tail = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE) {
              if (it < sherpa.pendingPcm.size) sherpa.pendingPcm[it] else 0f
            }
            sherpa.vad.acceptWaveform(tail)
          }
          sherpa.vad.flush()
          while (!sherpa.vad.empty()) {
            val seg = sherpa.vad.front()
            sherpa.vad.pop()
            decodeSherpaSegmentLocked(seg.samples)
          }
        }
        sherpa.vad.reset()
      } catch (t: Throwable) {
        Log.e(TAG, "Error finishing Sherpa-ONNX session", t)
        listener?.onError("Error finishing transcription: ${t.message}")
      } finally {
        audioQueue.clear()
        val finalText = assembler.getFullText()
        if (notifyFinish) listener?.onFinalized(finalText, reason)
        listener?.onStatusChanged("idle", null)
        if (listener === activeListener) activeListener = null
      }
      return
    }

    // Stopped right after a few words in another language: write those in that language too.
    val current = activeSessionChoice
    val lateSwitch = if (notifyFinish && current != null) languageTracker?.finish(current) else null
    languageTracker = null
    if (current != null && lateSwitch != null) {
      switchLanguageLocked(current, lateSwitch)
      if (sessionPtr == 0L) return // It failed, and already reported and closed everything.
    }

    val ptr = sessionPtr
    sessionPtr = 0L
    activeSessionChoice = null
    try {
      if (ptr != 0L) {
        if (notifyFinish) {
          val finishJson = TinyAsrNative.nativeSessionFinish(ptr)
          if (finishJson.isNotEmpty() && finishJson != "[]") {
            val delta = assembler.applyEventsJson(finishJson)
            listener?.onDelta(delta)
          }
        }
        TinyAsrNative.nativeSessionFree(ptr)
      }
    } catch (t: Throwable) {
      Log.e(TAG, "Error finalizing/freeing TinyASR session", t)
      listener?.onError("Error finishing transcription: ${t.message}")
    } finally {
      audioQueue.clear()
      val finalText = assembler.getFullText()
      if (notifyFinish) {
        listener?.onFinalized(finalText, reason)
      }
      listener?.onStatusChanged("idle", null)
      if (listener === activeListener) {
        activeListener = null
      }
    }
  }

  private fun ensurePinnedLocked() {
    if (!pinned) {
      try {
        TinyAsrNative.ensureLoaded()
        bigCoreCount = TinyAsrNative.nativePinToBigCores()
      } catch (_: Throwable) {
        bigCoreCount = 0
      }
      pinned = true
    }
  }

  private fun ensureLidLoadedLocked() {
    TinyAsrNative.ensureLoaded()
    ensurePinnedLocked()
    if (lidPtr != 0L) return

    val lidFile = modelManager.getLidFile()
    if (!lidFile.exists() || lidFile.length() < 100_000L) {
      throw IllegalStateException("TinyLID auto-detect model (${ModelManager.LID_FILE}) is not downloaded yet.")
    }
    val vadFile = modelManager.getVadFile()
    val vadPath = if (vadFile.exists() && vadFile.length() > 100_000L) vadFile.absolutePath else null

    val ptr = TinyAsrNative.nativeLidLoadFile(lidFile.absolutePath, vadPath)
    val threads = tinyThreads()
    TinyAsrNative.nativeLidSetThreads(ptr, threads)
    lidPtr = ptr
    Log.i(TAG, "Loaded TinyLID (threads=$threads, vad=${vadPath != null})")
  }

  private fun ensureTinyPackLoadedLocked(
    packFile: String,
    enableParagraphs: Boolean,
    maxCached: Int = maxCachedTinyPacks()
  ): CachedTinyPack {
    TinyAsrNative.ensureLoaded()
    ensurePinnedLocked()
    modelManager.ensureBundledAssetsExtracted()

    tinyPackCache[packFile]?.let { cached ->
      if (cached.paraEnabled != enableParagraphs) {
        applyParagraphModelLocked(cached, enableParagraphs)
      }
      activeTinyPack = cached
      return cached
    }

    while (tinyPackCache.size >= maxCached) {
      val eldestKey = tinyPackCache.keys.firstOrNull() ?: break
      val removed = tinyPackCache.remove(eldestKey)
      if (removed != null) {
        try {
          TinyAsrNative.nativeFreeModel(removed.ptr)
          Log.i(TAG, "Evicted cached TinyASR pack ${removed.packFile} (LRU cap=$maxCached)")
        } catch (t: Throwable) {
          Log.e(TAG, "Error freeing evicted model ${removed.packFile}", t)
        }
      }
    }

    val asrFile = modelManager.getModelFile(packFile)
    if (!asrFile.exists() || asrFile.length() < 1_000_000L) {
      throw IllegalStateException("Language pack '$packFile' is not downloaded yet. Open TinyDictate to download it.")
    }
    val vadFile = modelManager.getVadFile()
    if (!vadFile.exists() || vadFile.length() < 100_000L) {
      throw IllegalStateException("Silero VAD model (${ModelManager.VAD_FILE}) is missing. Open TinyDictate to download it.")
    }

    val crashPrefs = appContext.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
    crashPrefs.edit().putString(KEY_INFLIGHT_LOAD, packFile).commit()

    val ptr = try {
      TinyAsrNative.nativeLoadFile(asrFile.absolutePath, vadFile.absolutePath)
    } finally {
      crashPrefs.edit().remove(KEY_INFLIGHT_LOAD).commit()
    }

    val threads = tinyThreads()
    TinyAsrNative.nativeSetThreads(ptr, threads)

    val entry = CachedTinyPack(
      packFile = packFile,
      ptr = ptr,
      languages = TinyAsrNative.nativeGetLanguages(ptr).toList(),
      chunkMs = TinyAsrNative.nativeChunkMs(ptr),
      paraEnabled = false
    )
    applyParagraphModelLocked(entry, enableParagraphs)
    tinyPackCache[packFile] = entry
    activeTinyPack = entry

    Log.i(
      TAG,
      "Loaded TinyASR $packFile (langs=${entry.languages.joinToString()}, chunkMs=${entry.chunkMs}, threads=$threads, cached=${tinyPackCache.size}/$maxCached)"
    )
    return entry
  }

  private fun applyParagraphModelLocked(entry: CachedTinyPack, enable: Boolean) {
    val paraFile = modelManager.getParaFile()
    if (enable && paraFile.exists() && paraFile.length() > 100_000L) {
      val ok = TinyAsrNative.nativeSetParaFile(entry.ptr, paraFile.absolutePath)
      entry.paraEnabled = ok
    } else {
      TinyAsrNative.nativeSetParaFile(entry.ptr, null)
      entry.paraEnabled = false
    }
  }

  private fun resolveLanguageForPack(pack: CachedTinyPack, requested: String): String? {
    if (pack.languages.isEmpty()) return null
    val exact = pack.languages.firstOrNull { it.equals(requested, ignoreCase = true) }
    if (exact != null) return exact
    val base = requested.substringBefore('-').substringBefore('_')
    val prefixMatch = pack.languages.firstOrNull {
      it.equals(base, ignoreCase = true) ||
        it.startsWith("$base-", ignoreCase = true) ||
        it.startsWith("${base}_", ignoreCase = true)
    }
    return prefixMatch ?: pack.languages.firstOrNull()
  }

  private fun unloadTinyPacksOnlyLocked() {
    for (entry in tinyPackCache.values) {
      try {
        TinyAsrNative.nativeFreeModel(entry.ptr)
      } catch (t: Throwable) {
        Log.e(TAG, "Error freeing model ${entry.packFile}", t)
      }
    }
    tinyPackCache.clear()
    activeTinyPack = null
  }

  private fun unloadAllModelsLocked() {
    unloadTinyPacksOnlyLocked()
    sherpaBackend.unloadAll()
    if (lidPtr != 0L) {
      try {
        TinyAsrNative.nativeLidFree(lidPtr)
      } catch (t: Throwable) {
        Log.e(TAG, "Error freeing TinyLID", t)
      }
      lidPtr = 0L
    }
  }

  private fun scheduleIdleUnloadLocked(seconds: Int) {
    engineHandler.removeCallbacks(idleUnloadRunnable)
    engineHandler.postDelayed(idleUnloadRunnable, seconds.coerceAtLeast(15) * 1000L)
  }

  private fun flattenChunks(chunks: List<FloatArray>): FloatArray {
    val total = chunks.sumOf { it.size }
    if (total == 0) return FloatArray(0)
    val flat = FloatArray(total)
    var offset = 0
    for (c in chunks) {
      System.arraycopy(c, 0, flat, offset, c.size)
      offset += c.size
    }
    return flat
  }

  private fun computeRms(pcm: FloatArray): Float {
    if (pcm.isEmpty()) return 0f
    var sum = 0.0
    for (s in pcm) sum += (s * s).toDouble()
    return sqrt(sum / pcm.size).toFloat()
  }

  companion object {
    private const val TAG = "TinyAsrEngine"
    private const val CRASH_PREFS = "tinydictate_crash_guard"
    private const val KEY_INFLIGHT_LOAD = "inflight_load"

    // Initial auto-detect chunk cadence (each chunk = 100ms)
    private const val AUTO_MIN_PAUSE_CHECK_CHUNKS = 8
    private const val AUTO_FIRST_CHECK_CHUNKS = 16
    private const val AUTO_RECHECK_STEP_CHUNKS = 6
    private const val AUTO_PAUSE_TRIGGER_CHUNKS = 6
    private const val AUTO_MAX_WAIT_CHUNKS = 30

    private const val SAMPLE_RATE = AudioCapture.SAMPLE_RATE

    @Volatile
    private var instance: TinyAsrEngine? = null

    fun getInstance(context: Context): TinyAsrEngine {
      return instance ?: synchronized(this) {
        instance ?: TinyAsrEngine(context.applicationContext).also { instance = it }
      }
    }
  }
}
