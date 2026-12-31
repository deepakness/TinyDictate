package expo.modules.tinyasr.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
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
 * - TinyLID auto-detection (VAD-gated initial detection with confidence gating + between-sentence
 *   mid-dictation language switching with hysteresis)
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
  private var autoStopGraceMs = DEFAULT_IME_AUTO_STOP_GRACE_MS

  private class AutoDetectState(
    val candidates: List<LanguageChoice>,
    val candidateCsv: String,
    val settings: DictationSettings,
    val bufferedChunks: ArrayList<FloatArray> = ArrayList(),
    var hasSpoken: Boolean = false,
    var silenceAfterSpeechChunks: Int = 0,
    var chunksSinceFirstSpeech: Int = 0,
    var nextCheckAtChunks: Int = AUTO_FIRST_CHECK_CHUNKS,
    var retrySpeechTargetSamples: Int = AutoDetectPolicy.INITIAL_TARGET_SPEECH_SAMPLES
  )

  /**
   * Tracks the rolling audio of the current utterance *after* an EOU/pause so we can detect
   * between-sentence language switches in auto-detect mode without losing prior committed text.
   */
  private class MidSwitchState(
    val candidates: List<LanguageChoice>,
    val candidateCsv: String,
    val settings: DictationSettings,
    var armedAfterPause: Boolean = false,
    var speechStartedInSegment: Boolean = false,
    val segmentChunks: ArrayList<FloatArray> = ArrayList(),
    var chunksSinceSpeechStart: Int = 0,
    var lastCheckedAtChunks: Int = 0
  )

  /** Active Sherpa-ONNX VAD-segmented live dictation session. */
  private class SherpaLiveState(
    val spec: SherpaModelSpec,
    val languageHint: String,
    val vad: Vad,
    val pendingPcm: ArrayList<Float> = ArrayList(SherpaOnnxBackend.VAD_WINDOW_SIZE * 4),
    var sawSpeechInCurrentTurn: Boolean = false,
    var silentChunksSinceSpeech: Int = 0,
    var autoStopScheduledForSilence: Boolean = false
  )

  private var autoDetectState: AutoDetectState? = null
  private var midSwitchState: MidSwitchState? = null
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
      Log.i(TAG, "Post-EOU silence grace elapsed (${autoStopGraceMs}ms); finalizing session")
      listening.set(false)
      stopAudioCapture()
      activeListener?.onStatusChanged("finalizing", "End of speech detected")
      drainAudioQueueLocked(allowAutoStop = false)
      closeActiveLiveSessionLocked(notifyFinish = true, reason = "end_of_turn")
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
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
      ((mi.totalMem + (512L * 1024L * 1024L)) / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(1)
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
          val threads = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2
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
    autoStopGraceMsOverride: Long? = null,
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
      autoDetectState = null
      midSwitchState = null
      if (sessionPtr != 0L || sherpaLiveState != null) {
        closeActiveLiveSessionLocked(notifyFinish = false, reason = "superseded")
      }

      val settings = DictationSettings.load(appContext)
      val requestedLang = (languageOverride ?: settings.activeLanguage).trim()
      val requestedEngine = (engineOverride ?: settings.activeEngine).trim()
      autoStopEnabled = autoStopOnSilenceOverride ?: settings.autoStopOnSilence
      autoStopGraceMs = (autoStopGraceMsOverride ?: DEFAULT_IME_AUTO_STOP_GRACE_MS).coerceIn(300L, 10_000L)

      activeListener = listener
      assembler.reset()
      speechSeenInSession = false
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
              settings = settings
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
    val threads = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2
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
    midSwitchState = if (midSwitchCandidates != null &&
      midSwitchCandidates.size > 1 &&
      settings.autoSwitchLanguageMidDictation &&
      lidPtr != 0L
    ) {
      MidSwitchState(
        candidates = midSwitchCandidates,
        candidateCsv = midSwitchCandidates.map { it.code }.distinct().joinToString(","),
        settings = settings
      )
    } else {
      null
    }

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
        // For TinyASR, cancel post-EOU stop on speech energy; for Sherpa, real Silero VAD handles it.
        if (sherpaLiveState == null && rms > SPEECH_RMS_THRESHOLD) {
          engineHandler.removeCallbacks(autoStopRunnable)
        }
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
          if (computeRms(chunk) > SPEECH_RMS_THRESHOLD) {
            pendingAuto.hasSpoken = true
          }
          chunk = audioQueue.poll()
        }
        if (pendingAuto.hasSpoken || pendingAuto.bufferedChunks.size >= 4) {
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
      midSwitchState = null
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
    return ensureTinyPackLoadedLocked(packFile, enableParagraphs).ptr
  }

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
    val threads = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2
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
          autoState.bufferedChunks.add(chunk)
          if (autoState.bufferedChunks.size > AUTO_PREROLL_CHUNKS) {
            autoState.bufferedChunks.removeAt(0)
          }
          if (rms > SPEECH_RMS_THRESHOLD) {
            autoState.hasSpoken = true
            autoState.silenceAfterSpeechChunks = 0
            autoState.chunksSinceFirstSpeech = 1
            activeListener?.onStatusChanged("detecting", DictationSettings.LANG_AUTO)
          }
        } else {
          autoState.bufferedChunks.add(chunk)
          autoState.chunksSinceFirstSpeech++
          if (rms > SPEECH_RMS_THRESHOLD) {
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

    // 3. Normal live streaming into active TinyASR session (with optional between-sentence LID)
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
        state.autoStopScheduledForSilence = false
        engineHandler.removeCallbacks(autoStopRunnable)
      } else if (state.sawSpeechInCurrentTurn) {
        state.silentChunksSinceSpeech++
      }

      while (!state.vad.empty()) {
        val seg = state.vad.front()
        state.vad.pop()
        decodeSherpaSegmentLocked(seg.samples, allowAutoStop)
      }
    }

    // Schedule auto-stop at most once per silence period (decodeSherpaSegmentLocked already
    // schedules it when a segment completes; this covers speech followed by quiet without a new segment).
    if (allowAutoStop && autoStopEnabled && speechSeenInSession &&
      !state.autoStopScheduledForSilence &&
      state.silentChunksSinceSpeech >= 20
    ) {
      state.autoStopScheduledForSilence = true
      engineHandler.removeCallbacks(autoStopRunnable)
      engineHandler.postDelayed(autoStopRunnable, autoStopGraceMs)
    }
  }

  private fun decodeSherpaSegmentLocked(samples: FloatArray, allowAutoStop: Boolean) {
    if (samples.size < 1_600) return
    val out = sherpaBackend.decodeSegment(samples)
    if (out.detectedLanguage != null) {
      activeListener?.onStatusChanged("listening", out.detectedLanguage)
    }
    if (out.text.isNotEmpty()) {
      speechSeenInSession = true
      val delta = assembler.appendExternalText(out.text)
      activeListener?.onDelta(delta)
      if (allowAutoStop && autoStopEnabled) {
        sherpaLiveState?.autoStopScheduledForSilence = true
        engineHandler.removeCallbacks(autoStopRunnable)
        engineHandler.postDelayed(autoStopRunnable, autoStopGraceMs)
      }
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

    midSwitchState = if (midSwitchCandidates != null &&
      midSwitchCandidates.size > 1 &&
      settings.autoSwitchLanguageMidDictation &&
      lidPtr != 0L
    ) {
      MidSwitchState(
        candidates = midSwitchCandidates,
        candidateCsv = midSwitchCandidates.map { it.code }.distinct().joinToString(","),
        settings = settings
      )
    } else {
      null
    }
  }

  private fun pushChunkToTinySessionLocked(chunk: FloatArray, allowAutoStop: Boolean) {
    // Track rolling new-sentence PCM after a pause for between-sentence language switching.
    // Start counting only once speech begins after the pause so long pauses never exhaust checks.
    val mid = midSwitchState
    if (mid != null && mid.armedAfterPause) {
      if (!mid.speechStartedInSegment) {
        mid.segmentChunks.add(chunk)
        if (mid.segmentChunks.size > AUTO_PREROLL_CHUNKS) {
          mid.segmentChunks.removeAt(0)
        }
        if (computeRms(chunk) > SPEECH_RMS_THRESHOLD) {
          mid.speechStartedInSegment = true
          mid.chunksSinceSpeechStart = 1
          mid.lastCheckedAtChunks = 0
        }
      } else {
        mid.segmentChunks.add(chunk)
        if (mid.segmentChunks.size > MID_MAX_SEGMENT_CHUNKS) {
          mid.segmentChunks.removeAt(0)
        }
        mid.chunksSinceSpeechStart++
        if (maybeSwitchLanguageBetweenSentencesLocked(mid)) {
          return
        }
      }
    }

    val json = TinyAsrNative.nativeSessionPush(sessionPtr, chunk, chunk.size)
    if (json.isNotEmpty() && json != "[]") {
      val delta = assembler.applyEventsJson(json)
      if (assembler.hasAnyWords()) {
        speechSeenInSession = true
      }
      if (delta.newlyCommittedText.isNotEmpty() || delta.currentPartialText.isNotEmpty()) {
        engineHandler.removeCallbacks(autoStopRunnable)
      }
      activeListener?.onDelta(delta)

      if (delta.endOfTurnDetected) {
        // Sentence ended -> arm mid-dictation LID for the *next* sentence if user keeps speaking
        midSwitchState?.let {
          it.armedAfterPause = true
          it.speechStartedInSegment = false
          it.segmentChunks.clear()
          it.chunksSinceSpeechStart = 0
          it.lastCheckedAtChunks = 0
        }
        if (allowAutoStop && autoStopEnabled && speechSeenInSession) {
          Log.i(
            TAG,
            "End-of-turn detected (p=${delta.endOfTurnProbability}); scheduling auto-stop in ${autoStopGraceMs}ms"
          )
          engineHandler.removeCallbacks(autoStopRunnable)
          engineHandler.postDelayed(autoStopRunnable, autoStopGraceMs)
        }
      }
    }
  }

  /**
   * Checks whether the new utterance spoken after a pause/EOU is confidently in a different
   * candidate language. If so, seamlessly starts a continuation session in the new language
   * without touching any previously committed sentences.
   */
  private fun maybeSwitchLanguageBetweenSentencesLocked(mid: MidSwitchState): Boolean {
    val current = activeSessionChoice ?: return false
    if (lidPtr == 0L) return false
    if (mid.chunksSinceSpeechStart < MID_CHECK_MIN_CHUNKS) return false
    if (mid.chunksSinceSpeechStart - mid.lastCheckedAtChunks < MID_RECHECK_STEP_CHUNKS) return false
    mid.lastCheckedAtChunks = mid.chunksSinceSpeechStart

    val flat = flattenChunks(mid.segmentChunks)
    val speechSamples = TinyAsrNative.nativeLidSpeechSamples(lidPtr, flat, flat.size)
    if (speechSamples < AutoDetectPolicy.MID_SWITCH_MIN_SPEECH_SAMPLES) return false

    val raw = TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, mid.candidateCsv)
    val pred = AutoDetectPolicy.parseRawResult(raw)
    val switchTo = AutoDetectPolicy.decideMidDictationSwitch(pred, current, mid.candidates, speechSamples)

    if (switchTo == null) {
      // Confirmed same language or not confident enough; stop checking until the next pause/EOU
      if (speechSamples >= AutoDetectPolicy.MID_SWITCH_MIN_SPEECH_SAMPLES + 16_000) {
        mid.armedAfterPause = false
        mid.speechStartedInSegment = false
        mid.segmentChunks.clear()
        mid.chunksSinceSpeechStart = 0
        mid.lastCheckedAtChunks = 0
      }
      return false
    }

    Log.i(
      TAG,
      "Mid-dictation language switch: ${current.code} -> ${switchTo.code} (p=${pred?.probability})"
    )

    val replayChunks = ArrayList(mid.segmentChunks)
    val oldPtr = sessionPtr

    // Open the new session BEFORE freeing the old one so a damaged/missing pack never crashes
    // the engine thread or leaves the session pointer dangling.
    try {
      sherpaBackend.unloadRecognizerOnly()
      if (!tinyPackCache.containsKey(switchTo.packFile)) {
        activeListener?.onStatusChanged("loading", "Loading ${switchTo.label}…")
      }
      val pack = ensureTinyPackLoadedLocked(switchTo.packFile, mid.settings.enableParagraphs)
      val resolvedLang = resolveLanguageForPack(pack, switchTo.code)
        ?: throw IllegalStateException("Language '${switchTo.code}' is not in ${switchTo.packFile}")

      val newPtr = TinyAsrNative.nativeSessionNew(pack.ptr, resolvedLang, mid.settings.beamWidth, false)
      if (newPtr == 0L) {
        throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
      }
      applyCustomWordsToSessionLocked(newPtr, mid.settings.customWords)

      // Commit the swap only after the new session is ready
      sessionPtr = newPtr
      if (oldPtr != 0L) {
        TinyAsrNative.nativeSessionFree(oldPtr)
      }
      DictationSettings.update(appContext, mapOf("lastDetectedLanguage" to switchTo.code))
      activeSessionChoice = LanguageChoice(switchTo.packFile, resolvedLang, ModelCatalogNative.labelFor(resolvedLang))

      // Freeze all previously committed sentences so later `replace` events from tinypar never
      // delete pre-switch speech, and clear only pending partials from the old language.
      assembler.freezeCommittedSegment()
      mid.armedAfterPause = false
      mid.speechStartedInSegment = false
      mid.segmentChunks.clear()
      mid.chunksSinceSpeechStart = 0
      mid.lastCheckedAtChunks = 0
      activeListener?.onStatusChanged("listening", resolvedLang)

      for (c in replayChunks) {
        if (sessionPtr == 0L) break
        val json = TinyAsrNative.nativeSessionPush(sessionPtr, c, c.size)
        if (json.isNotEmpty() && json != "[]") {
          val delta = assembler.applyEventsJson(json)
          if (assembler.hasAnyWords()) speechSeenInSession = true
          activeListener?.onDelta(delta)
        }
      }
      return true
    } catch (t: Throwable) {
      Log.e(TAG, "Mid-dictation language switch failed", t)
      activeListener?.let { failLocked(it, t.message ?: "Failed to switch dictation language") }
      return true
    }
  }

  private fun failLocked(listener: DictationListener, message: String) {
    listening.set(false)
    stopAudioCapture()
    engineHandler.removeCallbacks(autoStopRunnable)
    autoDetectState = null
    midSwitchState = null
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
            decodeSherpaSegmentLocked(seg.samples, allowAutoStop = false)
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

    val ptr = sessionPtr
    sessionPtr = 0L
    activeSessionChoice = null
    midSwitchState = null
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
    val threads = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2
    TinyAsrNative.nativeLidSetThreads(ptr, threads)
    lidPtr = ptr
    Log.i(TAG, "Loaded TinyLID (threads=$threads, vad=${vadPath != null})")
  }

  private fun ensureTinyPackLoadedLocked(packFile: String, enableParagraphs: Boolean): CachedTinyPack {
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

    val maxCached = maxCachedTinyPacks()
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

    val threads = if (bigCoreCount > 0) bigCoreCount.coerceAtMost(4) else 2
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
    private const val DEFAULT_IME_AUTO_STOP_GRACE_MS = 2200L
    private const val SPEECH_RMS_THRESHOLD = 0.020f

    // Initial auto-detect chunk cadence (each chunk = 100ms)
    private const val AUTO_PREROLL_CHUNKS = 5
    private const val AUTO_MIN_PAUSE_CHECK_CHUNKS = 8
    private const val AUTO_FIRST_CHECK_CHUNKS = 16
    private const val AUTO_RECHECK_STEP_CHUNKS = 6
    private const val AUTO_PAUSE_TRIGGER_CHUNKS = 6
    private const val AUTO_MAX_WAIT_CHUNKS = 30

    // Between-sentence mid-dictation LID cadence (100ms chunks)
    private const val MID_CHECK_MIN_CHUNKS = 16
    private const val MID_RECHECK_STEP_CHUNKS = 6
    private const val MID_MAX_SEGMENT_CHUNKS = 35

    @Volatile
    private var instance: TinyAsrEngine? = null

    fun getInstance(context: Context): TinyAsrEngine {
      return instance ?: synchronized(this) {
        instance ?: TinyAsrEngine(context.applicationContext).also { instance = it }
      }
    }
  }
}
