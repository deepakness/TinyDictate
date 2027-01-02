package expo.modules.tinyasr.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.Vad
import java.util.LinkedHashMap
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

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
 * - Native TinyASR packs (LRU RAM cache: 1 on <6 GB, 2 on 6 GB, 3 on >=8 GB devices)
 * - Speculative initial streaming + async single-pass TinyLID on a dedicated worker thread, then
 *   CUSUM-based [LiveLanguageTracker] for mid-sentence language switching
 * - Sherpa-ONNX multi-model backend with primitive ring buffers and simulated streaming partials
 * - EOU-adaptive auto-stop, cursor-context biasing, and one-tap re-transcription of the last turn
 * - Shared big-core execution thread for both live dictation and streaming audio file transcription
 */
class TinyAsrEngine private constructor(context: Context) {
  private val appContext = context.applicationContext
  val modelManager = ModelManager(appContext)
  val sherpaBackend = SherpaOnnxBackend(modelManager)

  private val engineThread = HandlerThread("TinyAsrEngine").apply { start() }
  private val engineHandler = Handler(engineThread.looper)

  /** Dedicated worker so neural TinyLID inference never stalls live ASR streaming on engineThread. */
  private val lidThread = HandlerThread("TinyLidWorker").apply { start() }
  private val lidHandler = Handler(lidThread.looper)
  private val lidLock = ReentrantReadWriteLock()
  private val lidInFlight = AtomicBoolean(false)

  private var pinned = false
  private var bigCoreCount = 0

  private data class CachedTinyPack(
    val packFile: String,
    val ptr: Long,
    val languages: List<String>,
    val chunkMs: Int,
    var paraEnabled: Boolean
  )

  private class AudioChunk(val pcm: FloatArray, val rms: Float)

  // LRU cache of loaded TinyASR packs (1 on <6 GB, 2 on 6 GB, 3 on >=8 GB phones)
  private val tinyPackCache = LinkedHashMap<String, CachedTinyPack>(4, 0.75f, true)
  private var activeTinyPack: CachedTinyPack? = null

  @Volatile
  private var lidPtr: Long = 0L

  /** Bounded in-memory per-app language prior (never persisted to disk). */
  private val appLanguageMemory = AppLanguageMemory()

  // Live TinyASR session state (exclusively accessed on engineThread)
  private var sessionPtr: Long = 0L
  private var activeSessionChoice: LanguageChoice? = null
  private var activeListener: DictationListener? = null
  private val assembler = TranscriptAssembler()
  private var speechSeenInSession = false
  private var autoStopEnabled = true
  private var stopAfterSilenceMs = PauseDetector.DEFAULT_STOP_AFTER_MS
  private var pauseDetector = PauseDetector(stopAfterSilenceMs)
  private var activeContextText: String? = null
  private var activeAppPackage: String? = null
  private var liveSessionGeneration = 0

  /**
   * Speculative Auto-detect state: streams immediately into [prior] from chunk 0 for instant
   * words, while running single-pass TinyLID in parallel on the first ~1.2–2.8 s and seamlessly
   * rewinding from sample 0 if a different language wins.
   */
  private class SpeculativeConfirmState(
    val generation: Int,
    val prior: LanguageChoice,
    val candidates: List<LanguageChoice>,
    val candidateCsv: String,
    val settings: DictationSettings,
    val contextText: String?,
    val appPackage: String?,
    val gate: SpeechGate,
    val bufferedChunks: ArrayList<FloatArray> = ArrayList(),
    var firstBufferedSample: Long = 0L,
    var hasSpoken: Boolean = false,
    var silenceAfterSpeechChunks: Int = 0,
    var chunksSinceFirstSpeech: Int = 0,
    var nextCheckAtChunks: Int = AUTO_FIRST_CHECK_CHUNKS,
    var retrySpeechTargetSamples: Int = AutoDetectPolicy.INITIAL_TARGET_SPEECH_SAMPLES,
    var checkPending: Boolean = false
  )

  /** Active Sherpa-ONNX VAD-segmented live dictation session using zero-boxing ring buffers. */
  private class SherpaLiveState(
    val spec: SherpaModelSpec,
    val languageHint: String,
    val settings: DictationSettings,
    val vad: Vad,
    val pendingPcm: FloatRingBuffer = FloatRingBuffer(SherpaOnnxBackend.VAD_WINDOW_SIZE * 4),
    val vadWindow: FloatArray = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE),
    val activeSpeechPcm: FloatRingBuffer = FloatRingBuffer(SAMPLE_RATE * 16),
    var sawSpeechInCurrentTurn: Boolean = false,
    var silentChunksSinceSpeech: Int = 0,
    var stopRequested: Boolean = false,
    var lastPartialDecodeAtMs: Long = 0L,
    var partialIntervalMs: Long = SHERPA_PARTIAL_INTERVAL_MS
  )

  private var speculativeState: SpeculativeConfirmState? = null

  /** Set while auto-detect may still change the language of this dictation. */
  private var languageTracker: LiveLanguageTracker? = null
  private var trackerCandidatesCsv: String = ""
  private var sessionSettings: DictationSettings? = null

  /** Audio given to the current dictation so far. */
  private var sessionSamples = 0L
  private var lastPartialText = ""
  private var sherpaLiveState: SherpaLiveState? = null

  /** Bounded audio buffer of the current / most recently finished utterance for one-tap re-transcribe. */
  private val currentUtteranceAudio = FloatRingBuffer(RETRANSCRIBE_MAX_SAMPLES)

  /** Older audio was dropped, so the buffer no longer covers the whole dictation. */
  private var utteranceAudioTruncated = false
  @Volatile
  private var lastFinalizedAudio: FloatArray? = null

  private val listening = AtomicBoolean(false)
  private val fileBusy = AtomicBoolean(false)
  // 600 chunks = 60 seconds of 100ms audio so slower Sherpa models never drop mid-dictation speech.
  private val audioQueue = ArrayBlockingQueue<AudioChunk>(600)
  private var audioCapture: AudioCapture? = null

  private val idleUnloadRunnable = Runnable {
    if (!listening.get() && sessionPtr == 0L && speculativeState == null && sherpaLiveState == null) {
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
      speculativeState = null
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

  private fun isPowerSaveMode(): Boolean = try {
    val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    pm?.isPowerSaveMode == true
  } catch (_: Throwable) {
    false
  }

  private fun shouldUseLowCpu(): Boolean = getDeviceRamGb() <= 4 || isPowerSaveMode()

  private fun maxCachedTinyPacks(): Int = when {
    getDeviceRamGb() >= 8 -> 3
    getDeviceRamGb() >= 6 -> 2
    else -> 1
  }

  fun postToEngineThread(block: () -> Unit) {
    engineHandler.post(block)
  }

  fun isLiveListening(): Boolean = listening.get()

  internal fun setFileBusy(busy: Boolean) {
    fileBusy.set(busy)
  }

  fun isFileTranscribing(): Boolean = fileBusy.get()

  fun hasRecentUtteranceAudio(): Boolean = lastFinalizedAudio?.let { it.size >= 3_200 } == true

  fun clearRecentUtteranceAudio() {
    lastFinalizedAudio = null
  }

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
      if (fileBusy.get() || listening.get()) {
        onComplete?.invoke(Result.success(activeTinyPack?.languages ?: emptyList()))
        return@post
      }
      try {
        val settings = DictationSettings.load(appContext)
        val sherpaSpec = SherpaCatalogNative.find(settings.activeEngine)
        val preferredCodes = settings.preferredLanguages.mapNotNull { key ->
          key.substringAfter(':', "").trim().takeIf { it.isNotEmpty() }
        }
        if (sherpaSpec != null &&
          modelManager.hasSherpaModel(sherpaSpec.id) &&
          SherpaCatalogNative.supportsRequest(sherpaSpec, settings.activeLanguage, preferredCodes)
        ) {
          ensurePinnedLocked()
          val threads = tinyThreads()
          sherpaBackend.ensureLoaded(sherpaSpec, settings.activeLanguage, threads)
          scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
          onComplete?.invoke(Result.success(sherpaSpec.languages))
        } else {
          val installedPacks = modelManager.listInstalledModels()
            .map { it.fileName }
            .filter { it.endsWith(".tzf") }
          val targetPack = packFile ?: run {
            if (settings.activeLanguage.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) {
              val candidates = ModelCatalogNative.resolveAutoCandidates(installedPacks, settings.preferredLanguages)
              if (candidates.size > 1 && modelManager.hasLid()) {
                try {
                  ensureLidLoadedLocked()
                } catch (_: Throwable) {
                }
              }
              candidates.takeIf { it.isNotEmpty() }?.let {
                AutoDetectPolicy.fallbackCandidate(it, settings.lastDetectedLanguage, settings.activePackFile).packFile
              } ?: settings.activePackFile
            } else {
              settings.activePackFile
            }
          }
          if (!modelManager.hasModel(targetPack) || !modelManager.hasVad()) {
            onComplete?.invoke(Result.success(emptyList()))
            return@post
          }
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

  /** Whether [packFile] loads. Also false while the engine is in use, so nothing is interrupted. */
  fun checkPack(packFile: String, onComplete: (Boolean) -> Unit) {
    engineHandler.post {
      val idle = !listening.get() && !fileBusy.get() && sessionPtr == 0L &&
        speculativeState == null && sherpaLiveState == null
      val works = idle && try {
        val settings = DictationSettings.load(appContext)
        ensureTinyPackLoadedLocked(packFile, settings.enableParagraphs)
        scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
        true
      } catch (t: Throwable) {
        Log.e(TAG, "$packFile does not load", t)
        false
      }
      onComplete(works)
    }
  }

  fun unloadNow() {
    engineHandler.post {
      if (!listening.get() && sessionPtr == 0L && speculativeState == null && sherpaLiveState == null) {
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
    engineOverride: String? = null,
    contextText: String? = null,
    appPackage: String? = null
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
      speculativeState = null
      languageTracker = null
      trackerCandidatesCsv = ""
      if (sessionPtr != 0L || sherpaLiveState != null) {
        closeActiveLiveSessionLocked(notifyFinish = false, reason = "superseded")
      }

      liveSessionGeneration++
      val settings = DictationSettings.load(appContext)
      val requestedLang = (languageOverride ?: settings.activeLanguage).trim()
      val requestedEngine = (engineOverride ?: settings.activeEngine).trim()
      autoStopEnabled = autoStopOnSilenceOverride ?: settings.autoStopOnSilence
      stopAfterSilenceMs = stopAfterSilenceMsOverride ?: PauseDetector.DEFAULT_STOP_AFTER_MS
      pauseDetector = PauseDetector(stopAfterSilenceMs, SAMPLE_RATE)
      activeContextText = contextText?.trim()?.takeLast(CONTEXT_MAX_CHARS)?.ifBlank { null }
      activeAppPackage = appPackage

      activeListener = listener
      assembler.reset()
      currentUtteranceAudio.clear()
      utteranceAudioTruncated = false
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
          startSherpaLiveSessionLocked(listener, sherpaSpec, requestedLang, settings)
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

          val prior = resolvePriorCandidate(candidates, settings, activeContextText, activeAppPackage)

          if (candidates.size == 1 || !modelManager.hasLid()) {
            startTinyConcreteSessionLocked(listener, prior, settings, midSwitchCandidates = null)
          } else {
            ensureLidLoadedLocked()
            val candidateCsv = candidates.map { it.code }.distinct().joinToString(",")
            // Speculative streaming: start streaming in the likeliest prior immediately so words
            // appear in <300ms, while TinyLID confirms or seamlessly rewinds on the first ~1.5s.
            openTinySessionLocked(prior, settings, candidates)
            speculativeState = SpeculativeConfirmState(
              generation = liveSessionGeneration,
              prior = prior,
              candidates = candidates,
              candidateCsv = candidateCsv,
              settings = settings,
              contextText = activeContextText,
              appPackage = activeAppPackage,
              gate = SpeechGate { speechSamplesWithLock(it) }
            )
            listening.set(true)
            startAudioCaptureLocked(listener, initialStatusDetail = activeSessionChoice?.code ?: prior.code)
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

  private fun resolvePriorCandidate(
    candidates: List<LanguageChoice>,
    settings: DictationSettings,
    contextText: String?,
    appPackage: String?
  ): LanguageChoice {
    ScriptPrior.inferCandidate(contextText, candidates, settings.hinglish)?.let { return it }
    AutoDetectPolicy.matchCandidate(appLanguageMemory.recall(appPackage), candidates)?.let { return it }
    return AutoDetectPolicy.fallbackCandidate(
      candidates,
      settings.lastDetectedLanguage,
      settings.activePackFile
    )
  }

  private fun startSherpaLiveSessionLocked(
    listener: DictationListener,
    spec: SherpaModelSpec,
    requestedLang: String,
    settings: DictationSettings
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
      settings = settings,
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
    openTinySessionLocked(choice, settings, midSwitchCandidates)
    listening.set(true)
    startAudioCaptureLocked(listener, initialStatusDetail = activeSessionChoice?.code ?: choice.code)
  }

  private fun applyContextToSessionLocked(ptr: Long, customWords: String) {
    val title = customWords.trim().ifEmpty { null }
    // The Hindi model writes Devanagari, so Hindi in Latin letters would only mislead it.
    val desc = activeContextText?.takeUnless { assembler.hinglish }?.trim()?.takeLast(CONTEXT_MAX_CHARS)?.ifEmpty { null }
    if (title != null || desc != null) {
      TinyAsrNative.nativeSessionSetContext(ptr, title, desc, null, TinyAsrNative.DEFAULT_CONTEXT_SCORE)
    }
  }

  private fun startAudioCaptureLocked(listener: DictationListener, initialStatusDetail: String) {
    val capture = AudioCapture(
      onChunk = { pcm, normalizedLevel, rawRms ->
        if (!listening.get()) return@AudioCapture
        listener.onAudioLevel(normalizedLevel)
        val item = AudioChunk(pcm, rawRms)
        if (!audioQueue.offer(item)) {
          audioQueue.poll()
          audioQueue.offer(item)
        }
        engineHandler.post(drainAudioRunnable)
      },
      onError = { errMsg ->
        Log.e(TAG, "AudioCapture error: $errMsg")
        engineHandler.post {
          if (listener === activeListener) failLocked(listener, errMsg)
        }
      },
      context = appContext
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
      if (sessionPtr != 0L || sherpaLiveState != null) {
        activeListener?.onStatusChanged("finalizing", "Refining transcript…")
        drainAudioQueueLocked(allowAutoStop = false)
        // If user stopped before speculative initial confirmation completed, resolve it now.
        val pendingSpec = speculativeState
        if (pendingSpec != null && pendingSpec.hasSpoken && pendingSpec.bufferedChunks.size >= 4) {
          resolveSpeculativeSyncLocked(pendingSpec, force = true)
        }
        speculativeState = null
        closeActiveLiveSessionLocked(notifyFinish = true, reason = reason)
      } else if (activeListener != null) {
        speculativeState = null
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
      speculativeState = null
      languageTracker = null
      trackerCandidatesCsv = ""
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
   * Re-transcribes the most recently completed dictation in a newly selected language pack
   * without making the user re-speak.
   */
  fun retranscribeLastUtterance(
    packFile: String,
    languageCode: String,
    onComplete: (Result<String>) -> Unit
  ) {
    val pcm = lastFinalizedAudio
    if (pcm == null || pcm.size < 3_200 || listening.get() || fileBusy.get()) {
      onComplete(Result.failure(IllegalStateException("No recent utterance available to re-transcribe.")))
      return
    }
    engineHandler.post {
      if (listening.get() || fileBusy.get()) {
        onComplete(Result.failure(IllegalStateException("Engine is busy.")))
        return@post
      }
      try {
        val settings = DictationSettings.load(appContext)
        val pack = ensureTinyPackLoadedLocked(packFile, settings.enableParagraphs)
        val resolvedLang = resolveLanguageForPack(pack, languageCode)
          ?: throw IllegalStateException("Language '$languageCode' is not in $packFile")
        val piecesJson = TinyAsrNative.nativeTranscribePcm(pack.ptr, resolvedLang, pcm, settings.beamWidth)
        val text = TranscriptAssembler.formatFilePiecesJson(piecesJson).trim()
          .let { if (Hinglish.isWanted(settings, resolvedLang)) Hinglish.romanize(it) else it }
        DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to resolvedLang))
        appLanguageMemory.record(activeAppPackage, resolvedLang)
        scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
        onComplete(Result.success(text))
      } catch (t: Throwable) {
        Log.e(TAG, "retranscribeLastUtterance failed", t)
        onComplete(Result.failure(t))
      }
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
          .let { if (Hinglish.isWanted(settings, resolvedLang)) Hinglish.romanize(it) else it }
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

  internal fun analyzeLidForFile(pcm: FloatArray, candidatesCsv: String, exact: Boolean): AutoDetectPolicy.LidAnalysis? =
    analyzeLidWithLock(pcm, candidatesCsv, exact)

  internal fun speechSamplesForFile(pcm: FloatArray): Int = speechSamplesWithLock(pcm)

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
    // 1. Sherpa-ONNX VAD-segmented live streaming (with simulated streaming partials)
    val sherpa = sherpaLiveState
    if (sherpa != null) {
      var chunk = audioQueue.poll()
      while (chunk != null && sherpaLiveState != null) {
        pushChunkToSherpaLocked(sherpa, chunk.pcm, allowAutoStop)
        chunk = audioQueue.poll()
      }
      return
    }

    // 2. Normal live streaming into active TinyASR session (including speculative startup & live tracking)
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
    state.pendingPcm.push(chunk)

    while (state.pendingPcm.size >= SherpaOnnxBackend.VAD_WINDOW_SIZE) {
      state.pendingPcm.pollInto(state.vadWindow, SherpaOnnxBackend.VAD_WINDOW_SIZE)
      state.vad.acceptWaveform(state.vadWindow)
      if (state.vad.isSpeechDetected()) {
        state.sawSpeechInCurrentTurn = true
        state.silentChunksSinceSpeech = 0
        state.stopRequested = false
        engineHandler.removeCallbacks(autoStopRunnable)
        if (state.spec.supportsLivePartials) {
          state.activeSpeechPcm.push(state.vadWindow)
          state.activeSpeechPcm.trimToLast(SAMPLE_RATE * 15)
        }
      } else {
        state.silentChunksSinceSpeech++
      }

      while (!state.vad.empty()) {
        val seg = state.vad.front()
        state.vad.pop()
        state.activeSpeechPcm.clear()
        decodeSherpaSegmentLocked(state, seg.samples)
      }
    }

    // Simulated streaming partials for fast Sherpa models while speech is in progress.
    if (state.spec.supportsLivePartials &&
      state.vad.isSpeechDetected() &&
      state.activeSpeechPcm.size >= SHERPA_PARTIAL_MIN_SAMPLES
    ) {
      val now = SystemClock.elapsedRealtime()
      if (now - state.lastPartialDecodeAtMs >= state.partialIntervalMs) {
        state.lastPartialDecodeAtMs = now
        val t0 = SystemClock.elapsedRealtime()
        val out = sherpaBackend.decodeSegment(state.activeSpeechPcm.toFloatArray(), state.settings.customWords)
        val elapsed = SystemClock.elapsedRealtime() - t0
        // Adaptive backoff on slower CPUs so partial decodes never fall behind live audio.
        state.partialIntervalMs = maxOf(SHERPA_PARTIAL_INTERVAL_MS, elapsed * 3L)
        if (out.detectedLanguage != null) {
          activeListener?.onStatusChanged("listening", out.detectedLanguage)
        }
        if (out.text.isNotEmpty()) {
          speechSeenInSession = true
          activeListener?.onDelta(assembler.setExternalPartialText(writtenText(state, out)))
        }
      }
    }

    val silentMs = state.silentChunksSinceSpeech * SherpaOnnxBackend.VAD_WINDOW_SIZE * 1000L / SAMPLE_RATE
    if (allowAutoStop && autoStopEnabled && speechSeenInSession && !state.stopRequested &&
      silentMs >= stopAfterSilenceMs
    ) {
      state.stopRequested = true
      engineHandler.post(autoStopRunnable)
    } else if (allowAutoStop && autoStopEnabled && !speechSeenInSession &&
      silentMs >= PauseDetector.wordlessAfterMs(stopAfterSilenceMs)
    ) {
      engineHandler.post(nothingSaidRunnable)
    }
  }

  private fun decodeSherpaSegmentLocked(state: SherpaLiveState, samples: FloatArray) {
    if (samples.size < 1_600) return
    val out = sherpaBackend.decodeSegment(samples, state.settings.customWords)
    if (out.detectedLanguage != null) {
      activeListener?.onStatusChanged("listening", out.detectedLanguage)
    }
    if (out.text.isNotEmpty()) {
      speechSeenInSession = true
      val delta = assembler.appendExternalText(writtenText(state, out))
      activeListener?.onDelta(delta)
    }
  }

  private fun writtenText(state: SherpaLiveState, out: SherpaOnnxBackend.DecodeOutput): String =
    if (Hinglish.isWanted(state.settings, out.detectedLanguage ?: state.languageHint)) {
      Hinglish.romanize(out.text)
    } else {
      out.text
    }

  private fun advanceSpeculativeLocked(state: SpeculativeConfirmState, chunk: AudioChunk) {
    if (!state.hasSpoken) {
      state.bufferedChunks.add(chunk.pcm)
      if (state.bufferedChunks.size > SpeechGate.PREROLL_CHUNKS) {
        val dropped = state.bufferedChunks.removeAt(0)
        state.firstBufferedSample += dropped.size
      }
      if (state.gate.hasStarted(state.bufferedChunks, chunk.rms)) {
        state.hasSpoken = true
        state.silenceAfterSpeechChunks = 0
        state.chunksSinceFirstSpeech = 1
      }
      return
    }

    state.bufferedChunks.add(chunk.pcm)
    state.chunksSinceFirstSpeech++
    if (state.gate.isLoud(chunk.rms)) {
      state.silenceAfterSpeechChunks = 0
    } else {
      state.silenceAfterSpeechChunks++
    }

    val readyByCadence = state.chunksSinceFirstSpeech >= state.nextCheckAtChunks
    val readyByShortPause =
      state.chunksSinceFirstSpeech >= AUTO_MIN_PAUSE_CHECK_CHUNKS &&
        state.silenceAfterSpeechChunks >= AUTO_PAUSE_TRIGGER_CHUNKS
    val readyByTimeout = state.chunksSinceFirstSpeech >= AUTO_MAX_WAIT_CHUNKS

    if ((readyByCadence || readyByShortPause || readyByTimeout) && !state.checkPending) {
      dispatchSpeculativeCheckLocked(state, force = readyByTimeout)
    }
  }

  private fun dispatchSpeculativeCheckLocked(state: SpeculativeConfirmState, force: Boolean) {
    val flat = flattenChunks(state.bufferedChunks)
    if (flat.isEmpty()) {
      if (force) speculativeState = null
      return
    }
    if (!lidInFlight.compareAndSet(false, true)) return
    state.checkPending = true
    val gen = state.generation
    val csv = state.candidateCsv

    lidHandler.post {
      val analysis = try {
        analyzeLidWithLock(flat, csv, exact = true)
      } catch (t: Throwable) {
        Log.e(TAG, "Async speculative TinyLID failed", t)
        null
      } finally {
        lidInFlight.set(false)
      }
      engineHandler.post {
        val currentState = speculativeState
        if (currentState !== state || liveSessionGeneration != gen || sessionPtr == 0L) return@post
        currentState.checkPending = false
        applySpeculativeAnalysisLocked(currentState, analysis, force)
      }
    }
  }

  private fun resolveSpeculativeSyncLocked(state: SpeculativeConfirmState, force: Boolean) {
    val flat = flattenChunks(state.bufferedChunks)
    if (flat.isEmpty()) return
    val analysis = analyzeLidWithLock(flat, state.candidateCsv, exact = true)
    applySpeculativeAnalysisLocked(state, analysis, force)
  }

  private fun applySpeculativeAnalysisLocked(
    state: SpeculativeConfirmState,
    analysis: AutoDetectPolicy.LidAnalysis?,
    force: Boolean
  ) {
    val effectiveSpeechSamples = analysis?.speechSamples ?: 0
    val pausedEnough = state.silenceAfterSpeechChunks >= AUTO_PAUSE_TRIGGER_CHUNKS &&
      effectiveSpeechSamples >= AutoDetectPolicy.INITIAL_MIN_SPEECH_SAMPLES_ON_PAUSE

    if (!force && effectiveSpeechSamples < state.retrySpeechTargetSamples && !pausedEnough) {
      state.nextCheckAtChunks = state.chunksSinceFirstSpeech + AUTO_RECHECK_STEP_CHUNKS
      return
    }

    val decision = AutoDetectPolicy.decideInitialFromAnalysis(
      analysis = analysis,
      candidates = state.candidates,
      lastDetectedCode = state.prior.code,
      activePackFile = state.prior.packFile,
      force = force,
      contextText = state.contextText
    )

    when (decision) {
      is AutoDetectPolicy.Decision.WaitForMoreSpeech -> {
        state.retrySpeechTargetSamples = effectiveSpeechSamples + AutoDetectPolicy.INITIAL_RETRY_STEP_SAMPLES
        state.nextCheckAtChunks = state.chunksSinceFirstSpeech + AUTO_RECHECK_STEP_CHUNKS
      }

      is AutoDetectPolicy.Decision.Pick -> {
        speculativeState = null
        val chosen = decision.choice
        Log.i(
          TAG,
          "Speculative TinyLID resolved=${chosen.code} (prior=${state.prior.code}, p=${decision.probability}, confident=${decision.confident})"
        )
        if (decision.confident) {
          DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to chosen.code))
          appLanguageMemory.record(state.appPackage, chosen.code)
        }
        val current = activeSessionChoice ?: state.prior
        if (!chosen.code.equals(current.code, ignoreCase = true) || chosen.packFile != current.packFile) {
          val replay = ArrayList(state.bufferedChunks)
          val startSample = state.firstBufferedSample
          val sw = LiveLanguageTracker.Switch(
            choice = chosen,
            probability = decision.probability,
            startSample = startSample,
            replay = replay
          )
          switchLanguageLocked(current, sw)
          languageTracker?.markExternalSwitch(atChunkIndex = (startSample / AudioCapture.CHUNK_SAMPLES).toInt())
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

    val ptr = TinyAsrNative.nativeSessionNew(pack.ptr, resolvedLang, settings.beamWidth, shouldUseLowCpu())
    if (ptr == 0L) {
      throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
    }
    assembler.hinglish = Hinglish.isWanted(settings, resolvedLang)
    applyContextToSessionLocked(ptr, settings.customWords)
    sessionPtr = ptr
    activeSessionChoice = LanguageChoice(chosen.packFile, resolvedLang, ModelCatalogNative.labelFor(resolvedLang))

    followLanguageLocked(settings, midSwitchCandidates)
  }

  /** Lets auto-detect change the language while speaking, when the user allows it. */
  private fun followLanguageLocked(settings: DictationSettings, candidates: List<LanguageChoice>?) {
    sessionSettings = settings
    if (candidates != null &&
      candidates.size > 1 &&
      settings.autoSwitchLanguageMidDictation &&
      lidPtr != 0L
    ) {
      val csv = candidates.map { it.code }.distinct().joinToString(",")
      trackerCandidatesCsv = csv
      languageTracker = LiveLanguageTracker.withAnalyzer(
        candidates = candidates,
        analyze = { pcm, _, exact -> analyzeLidWithLock(pcm, csv, exact) }
      )
    } else {
      trackerCandidatesCsv = ""
      languageTracker = null
    }
  }

  private fun pushChunkToTinySessionLocked(chunk: AudioChunk, allowAutoStop: Boolean) {
    currentUtteranceAudio.push(chunk.pcm)
    if (currentUtteranceAudio.size > RETRANSCRIBE_MAX_SAMPLES) utteranceAudioTruncated = true
    currentUtteranceAudio.trimToLast(RETRANSCRIBE_MAX_SAMPLES)

    val heardWords = pushToSessionLocked(chunk.pcm)
    val silent = pauseDetector.push(chunk.pcm, heardWords, precomputedRms = chunk.rms)
    if (!silent) {
      engineHandler.removeCallbacks(autoStopRunnable)
    } else if (allowAutoStop && autoStopEnabled && speechSeenInSession) {
      engineHandler.post(autoStopRunnable)
    }
    if (allowAutoStop && autoStopEnabled && !speechSeenInSession && pauseDetector.nothingSaid) {
      engineHandler.post(nothingSaidRunnable)
    }

    val spec = speculativeState
    if (spec != null) {
      advanceSpeculativeLocked(spec, chunk)
      // Keep the tracker's rolling buffer warm even while speculative confirmation is in progress.
      val current = activeSessionChoice ?: return
      val lastEndSample = (assembler.lastWordEndSeconds() * SAMPLE_RATE).toLong()
      languageTracker?.pushAndPrepareCheck(chunk.pcm, current, assembler.wordCount(), chunk.rms, lastEndSample)
      return
    }

    val current = activeSessionChoice ?: return
    val tracker = languageTracker ?: return
    val lastEndSample = (assembler.lastWordEndSeconds() * SAMPLE_RATE).toLong()
    val req = tracker.pushAndPrepareCheck(chunk.pcm, current, assembler.wordCount(), chunk.rms, lastEndSample)
      ?: return

    // Dispatch single-pass TinyLID asynchronously so live ASR streaming never blocks.
    dispatchAsyncLiveLidLocked(tracker, req)
  }

  private fun dispatchAsyncLiveLidLocked(
    tracker: LiveLanguageTracker,
    req: LiveLanguageTracker.CheckRequest
  ) {
    if (!lidInFlight.compareAndSet(false, true)) return
    val csv = trackerCandidatesCsv
    val gen = liveSessionGeneration
    lidHandler.post {
      val analysis = try {
        analyzeLidWithLock(req.window, csv, req.exact)
      } catch (t: Throwable) {
        Log.e(TAG, "Async live TinyLID failed", t)
        null
      } finally {
        lidInFlight.set(false)
      }
      engineHandler.post {
        if (liveSessionGeneration != gen || sessionPtr == 0L || languageTracker !== tracker) return@post
        val current = activeSessionChoice ?: return@post
        val sw = tracker.applyAnalysis(req, analysis, current) ?: return@post
        switchLanguageLocked(current, sw)
      }
    }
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
      val ptr = TinyAsrNative.nativeSessionNew(pack.ptr, language, settings.beamWidth, shouldUseLowCpu())
      if (ptr == 0L) throw IllegalStateException("Failed to create TinyASR session for '$language'")
      assembler.hinglish = Hinglish.isWanted(settings, language)
      applyContextToSessionLocked(ptr, settings.customWords)
      sessionPtr = ptr
      activeSessionChoice = LanguageChoice(switch.choice.packFile, language, ModelCatalogNative.labelFor(language))
      DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to switch.choice.code))
      appLanguageMemory.record(activeAppPackage, switch.choice.code)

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
    speculativeState = null
    languageTracker = null
    trackerCandidatesCsv = ""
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
            sherpa.vadWindow.fill(0f)
            sherpa.pendingPcm.pollInto(sherpa.vadWindow, SherpaOnnxBackend.VAD_WINDOW_SIZE)
            sherpa.vad.acceptWaveform(sherpa.vadWindow)
          }
          sherpa.vad.flush()
          while (!sherpa.vad.empty()) {
            val seg = sherpa.vad.front()
            sherpa.vad.pop()
            decodeSherpaSegmentLocked(sherpa, seg.samples)
          }
        }
        sherpa.vad.reset()
      } catch (t: Throwable) {
        Log.e(TAG, "Error finishing Sherpa-ONNX session", t)
        listener?.onError("Error finishing transcription: ${t.message}")
      } finally {
        audioQueue.clear()
        lastFinalizedAudio = null
        val finalText = assembler.getFullText()
        if (notifyFinish) listener?.onFinalized(finalText, reason)
        listener?.onStatusChanged("idle", null)
        if (listener === activeListener) activeListener = null
      }
      return
    }

    // Stopped right after a few words in another language: synchronously run the last check.
    val current = activeSessionChoice
    val lateSwitch = if (notifyFinish && current != null) languageTracker?.finish(current) else null
    languageTracker = null
    trackerCandidatesCsv = ""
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
            val delta = assembler.applyEventsJson(finishJson, finished = true)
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
      // Re-transcribing replaces the whole dictation, so only offer it when all of its audio is here.
      lastFinalizedAudio = if (notifyFinish && speechSeenInSession && !utteranceAudioTruncated &&
        currentUtteranceAudio.size >= 3_200
      ) {
        currentUtteranceAudio.toFloatArray()
      } else {
        null
      }
      currentUtteranceAudio.clear()
      if (notifyFinish) {
        listener?.onFinalized(finalText, reason)
      }
      listener?.onStatusChanged("idle", null)
      if (listener === activeListener) {
        activeListener = null
      }
    }
  }

  private fun analyzeLidWithLock(
    pcm: FloatArray,
    candidatesCsv: String,
    exact: Boolean
  ): AutoDetectPolicy.LidAnalysis? = lidLock.read {
    val ptr = lidPtr
    if (ptr == 0L || pcm.isEmpty()) return null
    val raw = TinyAsrNative.nativeLidAnalyze(ptr, pcm, pcm.size, candidatesCsv, exact)
    AutoDetectPolicy.parseAnalysis(raw)
  }

  private fun speechSamplesWithLock(pcm: FloatArray): Int = lidLock.read {
    val ptr = lidPtr
    if (ptr == 0L || pcm.isEmpty()) return -1
    TinyAsrNative.nativeLidSpeechSamples(ptr, pcm, pcm.size)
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

    lidLock.write {
      if (lidPtr != 0L) return
      val ptr = TinyAsrNative.nativeLidLoadFile(lidFile.absolutePath, vadPath)
      val threads = tinyThreads()
      TinyAsrNative.nativeLidSetThreads(ptr, threads)
      lidPtr = ptr
      Log.i(TAG, "Loaded TinyLID (threads=$threads, vad=${vadPath != null})")
    }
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

  private fun resolveLanguageForPack(pack: CachedTinyPack, requested: String): String? =
    ModelCatalogNative.resolveModelLanguage(pack.packFile, pack.languages, requested)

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
    lastFinalizedAudio = null
    lidLock.write {
      if (lidPtr != 0L) {
        try {
          TinyAsrNative.nativeLidFree(lidPtr)
        } catch (t: Throwable) {
          Log.e(TAG, "Error freeing TinyLID", t)
        }
        lidPtr = 0L
      }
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

  companion object {
    private const val TAG = "TinyAsrEngine"
    private const val CRASH_PREFS = "tinydictate_crash_guard"
    private const val KEY_INFLIGHT_LOAD = "inflight_load"

    // Initial auto-detect chunk cadence (each chunk = 100ms)
    private const val AUTO_MIN_PAUSE_CHECK_CHUNKS = 8
    private const val AUTO_FIRST_CHECK_CHUNKS = 14
    private const val AUTO_RECHECK_STEP_CHUNKS = 6
    private const val AUTO_PAUSE_TRIGGER_CHUNKS = 6
    private const val AUTO_MAX_WAIT_CHUNKS = 28

    private const val CONTEXT_MAX_CHARS = 240
    private const val RETRANSCRIBE_MAX_SAMPLES = AudioCapture.SAMPLE_RATE * 12

    private const val SHERPA_PARTIAL_MIN_SAMPLES = AudioCapture.SAMPLE_RATE / 2 // 0.5 s
    private const val SHERPA_PARTIAL_INTERVAL_MS = 950L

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
