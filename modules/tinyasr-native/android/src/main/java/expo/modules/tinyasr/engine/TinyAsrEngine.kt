package expo.modules.tinyasr.engine

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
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
  val loadedPackFile: String?,
  val loadedLanguages: List<String>,
  val chunkMs: Int,
  val isListening: Boolean,
  val error: String?
)

/**
 * Process-wide singleton managing the native TinyASR model, optional TinyLID auto-detector,
 * and live streaming session.
 *
 * Threading guarantees:
 * - Every JNI call into `tinyasr_models`, `tinyasr_session`, and `TinylidModel` runs strictly
 *   on `engineThread` (pinned to Android's big CPU cores).
 * - At most ONE language pack (plus optional TinyLID) is resident in RAM at any time.
 * - Model memory is automatically freed after `idleUnloadSeconds` of inactivity.
 */
class TinyAsrEngine private constructor(context: Context) {
  private val appContext = context.applicationContext
  val modelManager = ModelManager(appContext)

  private val engineThread = HandlerThread("TinyAsrEngine").apply { start() }
  private val engineHandler = Handler(engineThread.looper)

  private var pinned = false
  private var bigCoreCount = 0

  // Exclusively accessed on engineThread:
  private var modelPtr: Long = 0L
  private var loadedPackFile: String? = null
  private var loadedParaEnabled: Boolean = false
  private var loadedLanguages: List<String> = emptyList()
  private var chunkMs: Int = 0

  private var lidPtr: Long = 0L

  private var sessionPtr: Long = 0L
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
    var speechChunks: Int = 0,
    var silenceAfterSpeechChunks: Int = 0,
    var chunksSinceFirstSpeech: Int = 0,
    var nextRetrySpeechChunks: Int = AUTO_SPEECH_CHUNKS_TARGET
  )

  private var autoDetectState: AutoDetectState? = null

  private val listening = AtomicBoolean(false)
  private val audioQueue = ArrayBlockingQueue<FloatArray>(40) // up to ~4s buffer
  private var audioCapture: AudioCapture? = null

  private val idleUnloadRunnable = Runnable {
    if (!listening.get() && sessionPtr == 0L && autoDetectState == null && (modelPtr != 0L || lidPtr != 0L)) {
      Log.i(TAG, "Unloading idle TinyASR/TinyLID models ($loadedPackFile) to free RAM")
      unloadModelLocked()
    }
  }

  private val autoStopRunnable = Runnable {
    if (listening.get() && sessionPtr != 0L && speechSeenInSession && autoStopEnabled) {
      Log.i(TAG, "Post-EOU silence grace elapsed (${autoStopGraceMs}ms); finalizing session")
      listening.set(false)
      stopAudioCapture()
      activeListener?.onStatusChanged("finalizing", "End of speech detected")
      drainAudioQueueLocked(allowAutoStop = false)
      closeSessionLocked(notifyFinish = true, reason = "end_of_turn")
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  private val drainAudioRunnable = Runnable {
    drainAudioQueueLocked()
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
      result.set(
        EngineInfo(
          nativeLoaded = nativeOk,
          version = ver,
          bigCores = bigCoreCount,
          loadedPackFile = loadedPackFile,
          loadedLanguages = loadedLanguages,
          chunkMs = chunkMs,
          isListening = listening.get(),
          error = TinyAsrNative.getLoadError()
        )
      )
      latch.countDown()
    }
    latch.await(3, TimeUnit.SECONDS)
    return result.get() ?: EngineInfo(
      nativeLoaded = TinyAsrNative.isLoaded(),
      version = 0,
      bigCores = bigCoreCount,
      loadedPackFile = loadedPackFile,
      loadedLanguages = loadedLanguages,
      chunkMs = chunkMs,
      isListening = listening.get(),
      error = TinyAsrNative.getLoadError()
    )
  }

  fun warmUp(packFile: String? = null, onComplete: ((Result<List<String>>) -> Unit)? = null) {
    engineHandler.post {
      try {
        val settings = DictationSettings.load(appContext)
        val targetPack = packFile ?: settings.activePackFile
        ensureModelLoadedLocked(targetPack, settings.enableParagraphs)
        scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
        onComplete?.invoke(Result.success(loadedLanguages))
      } catch (t: Throwable) {
        Log.e(TAG, "warmUp failed", t)
        onComplete?.invoke(Result.failure(t))
      }
    }
  }

  fun unloadNow() {
    engineHandler.post {
      if (!listening.get() && sessionPtr == 0L && autoDetectState == null) {
        unloadModelLocked()
      }
    }
  }

  fun startDictation(
    listener: DictationListener,
    packFileOverride: String? = null,
    languageOverride: String? = null,
    autoStopOnSilenceOverride: Boolean? = null,
    autoStopGraceMsOverride: Long? = null
  ) {
    // Stop any previous audio capture immediately so mic is released before re-acquiring
    stopAudioCapture()

    engineHandler.post {
      engineHandler.removeCallbacks(idleUnloadRunnable)
      engineHandler.removeCallbacks(autoStopRunnable)
      // Cleanly close any stale session first
      autoDetectState = null
      if (sessionPtr != 0L) {
        closeSessionLocked(notifyFinish = false, reason = "superseded")
      }

      val settings = DictationSettings.load(appContext)
      val requestedLang = (languageOverride ?: settings.activeLanguage).trim()
      val isAuto = requestedLang.equals(DictationSettings.LANG_AUTO, ignoreCase = true)
      autoStopEnabled = autoStopOnSilenceOverride ?: settings.autoStopOnSilence
      autoStopGraceMs = (autoStopGraceMsOverride ?: DEFAULT_IME_AUTO_STOP_GRACE_MS).coerceIn(300L, 10_000L)

      activeListener = listener
      assembler.reset()
      speechSeenInSession = false
      audioQueue.clear()

      try {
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
            // Single language or TinyLID not downloaded yet -> zero-latency direct start
            val direct = candidates.firstOrNull { it.packFile == settings.activePackFile } ?: candidates.first()
            startConcreteSessionLocked(listener, direct.packFile, direct.code, settings)
          } else {
            // Live TinyLID auto-detection across the user's installed languages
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
          startConcreteSessionLocked(listener, packFile, requestedLang, settings)
        }
      } catch (t: Throwable) {
        Log.e(TAG, "startDictation failed", t)
        failLocked(listener, t.message ?: "Failed to start dictation")
      }
    }
  }

  private fun startConcreteSessionLocked(
    listener: DictationListener,
    packFile: String,
    requestedLang: String,
    settings: DictationSettings
  ) {
    listener.onStatusChanged("loading", "Loading $packFile…")
    ensureModelLoadedLocked(packFile, settings.enableParagraphs)

    val resolvedLang = resolveLanguageForLoadedModel(requestedLang)
      ?: throw IllegalStateException(
        "Language '$requestedLang' is not in $packFile (available: ${loadedLanguages.joinToString()})"
      )

    val ptr = TinyAsrNative.nativeSessionNew(
      modelPtr,
      resolvedLang,
      settings.beamWidth,
      false
    )
    if (ptr == 0L) {
      throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
    }
    sessionPtr = ptr
    listening.set(true)
    startAudioCaptureLocked(listener, initialStatusDetail = resolvedLang)
  }

  private fun startAudioCaptureLocked(listener: DictationListener, initialStatusDetail: String) {
    val capture = AudioCapture(
      onChunk = { pcm, rms ->
        if (!listening.get()) return@AudioCapture
        listener.onAudioLevel(rms)
        if (rms > SPEECH_RMS_THRESHOLD) {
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
    listening.set(false)
    stopAudioCapture()
    engineHandler.post {
      engineHandler.removeCallbacks(autoStopRunnable)
      val pendingAuto = autoDetectState
      if (pendingAuto != null) {
        // Drain any remaining queued audio chunks into pendingAuto before forcing detection
        var chunk = audioQueue.poll()
        while (chunk != null) {
          pendingAuto.bufferedChunks.add(chunk)
          if (computeRms(chunk) > SPEECH_RMS_THRESHOLD) {
            pendingAuto.hasSpoken = true
            pendingAuto.speechChunks++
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

      if (sessionPtr != 0L) {
        activeListener?.onStatusChanged("finalizing", "Refining transcript…")
        drainAudioQueueLocked(allowAutoStop = false)
        closeSessionLocked(notifyFinish = true, reason = reason)
      } else if (activeListener != null) {
        activeListener?.onStatusChanged("idle", null)
        activeListener = null
      }
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  fun cancelDictation() {
    listening.set(false)
    stopAudioCapture()
    engineHandler.post {
      engineHandler.removeCallbacks(autoStopRunnable)
      autoDetectState = null
      audioQueue.clear()
      if (sessionPtr != 0L) {
        closeSessionLocked(notifyFinish = false, reason = "cancelled")
      }
      activeListener?.onStatusChanged("idle", null)
      activeListener = null
      val settings = DictationSettings.load(appContext)
      scheduleIdleUnloadLocked(settings.idleUnloadSeconds)
    }
  }

  /**
   * Synchronous full-context PCM transcription (runs on engineThread, awaits result).
   * Useful for testing the native engine end-to-end or transcribing recorded notes.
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
        ensureModelLoadedLocked(packFile, settings.enableParagraphs)
        val resolvedLang = resolveLanguageForLoadedModel(lang)
          ?: throw IllegalStateException("Language '$lang' not supported by $packFile")
        val piecesJson = TinyAsrNative.nativeTranscribePcm(modelPtr, resolvedLang, pcm, beam)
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

  private fun stopAudioCapture() {
    val cap = audioCapture
    audioCapture = null
    cap?.stop()
  }

  private fun drainAudioQueueLocked(allowAutoStop: Boolean = true) {
    // 1. If waiting for TinyLID auto-detection, accumulate audio & detect once enough speech arrives
    val autoState = autoDetectState
    if (autoState != null) {
      var chunk = audioQueue.poll()
      while (chunk != null && autoDetectState != null) {
        val rms = computeRms(chunk)
        if (!autoState.hasSpoken) {
          // Keep a compact 0.5s pre-roll before speech begins
          autoState.bufferedChunks.add(chunk)
          if (autoState.bufferedChunks.size > AUTO_PREROLL_CHUNKS) {
            autoState.bufferedChunks.removeAt(0)
          }
          if (rms > SPEECH_RMS_THRESHOLD) {
            autoState.hasSpoken = true
            autoState.speechChunks = 1
            autoState.silenceAfterSpeechChunks = 0
            autoState.chunksSinceFirstSpeech = 1
            activeListener?.onStatusChanged("detecting", DictationSettings.LANG_AUTO)
          }
        } else {
          autoState.bufferedChunks.add(chunk)
          autoState.chunksSinceFirstSpeech++
          if (rms > SPEECH_RMS_THRESHOLD) {
            autoState.speechChunks++
            autoState.silenceAfterSpeechChunks = 0
          } else {
            autoState.silenceAfterSpeechChunks++
          }

          val readyBySpeech = autoState.speechChunks >= autoState.nextRetrySpeechChunks
          val readyByShortPause =
            autoState.speechChunks >= AUTO_MIN_SPEECH_CHUNKS &&
              autoState.silenceAfterSpeechChunks >= AUTO_PAUSE_TRIGGER_CHUNKS
          val readyByTimeout = autoState.chunksSinceFirstSpeech >= AUTO_MAX_WAIT_CHUNKS

          if (readyBySpeech || readyByShortPause || readyByTimeout) {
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

    // 2. Normal live streaming into active TinyASR session
    val ptr = sessionPtr
    if (ptr == 0L) {
      audioQueue.clear()
      return
    }
    var chunk = audioQueue.poll()
    while (chunk != null && sessionPtr != 0L) {
      pushChunkToSessionLocked(chunk, allowAutoStop)
      chunk = audioQueue.poll()
    }
  }

  private fun runAutoDetectAndStartSessionLocked(state: AutoDetectState, force: Boolean) {
    val totalSamples = state.bufferedChunks.sumOf { it.size }
    if (totalSamples == 0) {
      if (force) autoDetectState = null
      return
    }

    val flat = FloatArray(totalSamples)
    var offset = 0
    for (c in state.bufferedChunks) {
      System.arraycopy(c, 0, flat, offset, c.size)
      offset += c.size
    }

    val rawResult = if (lidPtr != 0L) {
      TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, state.candidateCsv)
    } else {
      null
    }

    if (rawResult == null && !force && state.chunksSinceFirstSpeech < AUTO_MAX_WAIT_CHUNKS) {
      // Silero VAD inside TinyLID did not confirm enough speech yet -> wait a bit longer
      state.nextRetrySpeechChunks = state.speechChunks + 5
      return
    }

    val detectedCode = rawResult?.substringBefore(':')?.trim()
    val detectedProb = rawResult?.substringAfter(':', "0")?.toFloatOrNull() ?: 0f
    Log.i(
      TAG,
      "TinyLID detected=$detectedCode (p=$detectedProb) from candidates=[${state.candidateCsv}] (${totalSamples / 16000f}s)"
    )

    val chosen = matchCandidate(detectedCode, state.candidates)
      ?: state.candidates.firstOrNull { it.packFile == state.settings.activePackFile }
      ?: state.candidates.first()

    val bufferedToReplay = ArrayList(state.bufferedChunks)
    autoDetectState = null

    if (loadedPackFile != chosen.packFile) {
      activeListener?.onStatusChanged("loading", "Loading ${chosen.label}…")
    }
    ensureModelLoadedLocked(chosen.packFile, state.settings.enableParagraphs)

    val resolvedLang = resolveLanguageForLoadedModel(chosen.code)
      ?: throw IllegalStateException("Language '${chosen.code}' is not in ${chosen.packFile}")

    val ptr = TinyAsrNative.nativeSessionNew(
      modelPtr,
      resolvedLang,
      state.settings.beamWidth,
      false
    )
    if (ptr == 0L) {
      throw IllegalStateException("Failed to create TinyASR session for '$resolvedLang'")
    }
    sessionPtr = ptr

    if (listening.get()) {
      activeListener?.onStatusChanged("listening", resolvedLang)
    }

    // Replay all buffered audio so zero syllables from the beginning of speech are lost
    for (c in bufferedToReplay) {
      if (sessionPtr == 0L) break
      pushChunkToSessionLocked(c, allowAutoStop = !force)
    }
  }

  private fun matchCandidate(code: String?, candidates: List<LanguageChoice>): LanguageChoice? {
    if (code.isNullOrBlank()) return null
    val exact = candidates.firstOrNull { it.code.equals(code, ignoreCase = true) }
    if (exact != null) return exact
    val base = code.substringBefore('-').substringBefore('_')
    return candidates.firstOrNull {
      it.code.equals(base, ignoreCase = true) ||
        it.code.startsWith("$base-", ignoreCase = true) ||
        it.code.startsWith("${base}_", ignoreCase = true)
    }
  }

  private fun pushChunkToSessionLocked(chunk: FloatArray, allowAutoStop: Boolean) {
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

      if (allowAutoStop && autoStopEnabled && speechSeenInSession && delta.endOfTurnDetected) {
        Log.i(
          TAG,
          "End-of-turn detected (p=${delta.endOfTurnProbability}); scheduling auto-stop in ${autoStopGraceMs}ms"
        )
        engineHandler.removeCallbacks(autoStopRunnable)
        engineHandler.postDelayed(autoStopRunnable, autoStopGraceMs)
      }
    }
  }

  /** Reports a fatal error first, then closes the session, which returns the listener to idle. */
  private fun failLocked(listener: DictationListener, message: String) {
    listening.set(false)
    stopAudioCapture()
    engineHandler.removeCallbacks(autoStopRunnable)
    autoDetectState = null
    listener.onError(message)
    if (listener === activeListener) {
      closeSessionLocked(notifyFinish = false, reason = "error")
      scheduleIdleUnloadLocked(DictationSettings.load(appContext).idleUnloadSeconds)
    }
  }

  private fun closeSessionLocked(notifyFinish: Boolean, reason: String) {
    val ptr = sessionPtr
    sessionPtr = 0L
    val listener = activeListener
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

  private fun ensureLidLoadedLocked() {
    TinyAsrNative.ensureLoaded()
    if (!pinned) {
      bigCoreCount = TinyAsrNative.nativePinToBigCores()
      pinned = true
    }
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

  private fun ensureModelLoadedLocked(packFile: String, enableParagraphs: Boolean) {
    TinyAsrNative.ensureLoaded()
    if (!pinned) {
      bigCoreCount = TinyAsrNative.nativePinToBigCores()
      pinned = true
    }

    // Ensure any bundled assets are extracted if present
    modelManager.ensureBundledAssetsExtracted()

    if (modelPtr != 0L && loadedPackFile == packFile) {
      if (loadedParaEnabled != enableParagraphs) {
        applyParagraphModelLocked(enableParagraphs)
      }
      return
    }

    unloadAsrModelOnlyLocked()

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

    modelPtr = ptr
    loadedPackFile = packFile
    loadedLanguages = TinyAsrNative.nativeGetLanguages(ptr).toList()
    chunkMs = TinyAsrNative.nativeChunkMs(ptr)
    applyParagraphModelLocked(enableParagraphs)

    Log.i(
      TAG,
      "Loaded TinyASR $packFile (langs=${loadedLanguages.joinToString()}, chunkMs=$chunkMs, threads=$threads)"
    )
  }

  private fun applyParagraphModelLocked(enable: Boolean) {
    if (modelPtr == 0L) return
    val paraFile = modelManager.getParaFile()
    if (enable && paraFile.exists() && paraFile.length() > 100_000L) {
      val ok = TinyAsrNative.nativeSetParaFile(modelPtr, paraFile.absolutePath)
      loadedParaEnabled = ok
    } else {
      TinyAsrNative.nativeSetParaFile(modelPtr, null)
      loadedParaEnabled = false
    }
  }

  private fun resolveLanguageForLoadedModel(requested: String): String? {
    if (loadedLanguages.isEmpty()) return null
    val exact = loadedLanguages.firstOrNull { it.equals(requested, ignoreCase = true) }
    if (exact != null) return exact
    val base = requested.substringBefore('-').substringBefore('_')
    val prefixMatch = loadedLanguages.firstOrNull {
      it.equals(base, ignoreCase = true) ||
        it.startsWith("$base-", ignoreCase = true) ||
        it.startsWith("${base}_", ignoreCase = true)
    }
    return prefixMatch ?: loadedLanguages.firstOrNull()
  }

  private fun unloadAsrModelOnlyLocked() {
    if (modelPtr != 0L) {
      try {
        TinyAsrNative.nativeFreeModel(modelPtr)
      } catch (t: Throwable) {
        Log.e(TAG, "Error freeing model", t)
      }
      modelPtr = 0L
      loadedPackFile = null
      loadedLanguages = emptyList()
      loadedParaEnabled = false
      chunkMs = 0
    }
  }

  private fun unloadModelLocked() {
    unloadAsrModelOnlyLocked()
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
    private const val SPEECH_RMS_THRESHOLD = 0.025f

    // Auto-detect chunk thresholds (each chunk = 100ms)
    private const val AUTO_PREROLL_CHUNKS = 5
    private const val AUTO_MIN_SPEECH_CHUNKS = 4
    private const val AUTO_SPEECH_CHUNKS_TARGET = 10
    private const val AUTO_PAUSE_TRIGGER_CHUNKS = 5
    private const val AUTO_MAX_WAIT_CHUNKS = 22

    @Volatile
    private var instance: TinyAsrEngine? = null

    fun getInstance(context: Context): TinyAsrEngine {
      return instance ?: synchronized(this) {
        instance ?: TinyAsrEngine(context.applicationContext).also { instance = it }
      }
    }
  }
}
