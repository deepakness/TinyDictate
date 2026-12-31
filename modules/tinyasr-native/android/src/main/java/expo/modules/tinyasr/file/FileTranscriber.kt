package expo.modules.tinyasr.file

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import expo.modules.tinyasr.engine.AutoDetectPolicy
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.LanguageChoice
import expo.modules.tinyasr.engine.ModelCatalogNative
import expo.modules.tinyasr.engine.SherpaCatalogNative
import expo.modules.tinyasr.engine.SherpaModelSpec
import expo.modules.tinyasr.engine.SherpaOnnxBackend
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TinyAsrNative
import expo.modules.tinyasr.engine.TranscriptAssembler
import org.json.JSONArray
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

data class FileTranscriptSegment(
  val start: Double,
  val end: Double,
  val text: String,
  val language: String
)

/**
 * Incremental progress event emitted to JS while transcribing (carries only [newSegments] added
 * since the previous event so long multi-hour recordings stay O(1) per tick).
 */
data class FileTranscriptionUpdate(
  val jobId: String,
  val state: String, // "running" | "done" | "cancelled" | "error"
  /** The text is in [TranscriptStore] under [jobId]. */
  val saved: Boolean,
  val uri: String,
  val fileName: String,
  val sizeBytes: Long,
  val progress: Double, // 0..1
  val decodedSeconds: Double,
  val totalSeconds: Double,
  val etaSeconds: Double, // -1 if unknown
  val speedX: Double,
  val wordsPerSecond: Double,
  val wordCount: Int,
  val detectedLanguage: String,
  val engineUsed: String,
  val newSegments: List<FileTranscriptSegment>,
  val totalSegments: Int,
  val error: String? = null
)

/**
 * Full persisted snapshot kept in memory so leaving the progress screen (or a JS reload)
 * restores the running job, Cancel button, and all transcribed segments seamlessly.
 */
data class FileTranscriptionSnapshot(
  val jobId: String,
  val state: String,
  val uri: String,
  val fileName: String,
  val sizeBytes: Long,
  val progress: Double,
  val decodedSeconds: Double,
  val totalSeconds: Double,
  val etaSeconds: Double,
  val speedX: Double,
  val wordsPerSecond: Double,
  val wordCount: Int,
  val detectedLanguage: String,
  val engineUsed: String,
  val segments: List<FileTranscriptSegment>,
  val error: String? = null
)

interface FileTranscriptionListener {
  fun onUpdate(update: FileTranscriptionUpdate)
}

/**
 * Unlimited-length offline audio file transcriber supporting both TinyASR (`tinyasr_file_*` with
 * bounded ~2-3 MiB sliding window) and Sherpa-ONNX (Silero VAD segmented decoding).
 */
class FileTranscriber private constructor(context: Context) {
  private val appContext = context.applicationContext
  private val engine = TinyAsrEngine.getInstance(appContext)
  private val running = AtomicBoolean(false)
  private val cancelled = AtomicBoolean(false)
  private val lock = Any()

  /** Set when a job is stopped only to start again with other choices. */
  @Volatile
  private var discardText = false

  /** The job to run as soon as the cancelled one has let go of the engine. */
  private var pendingLaunch: (() -> Unit)? = null

  /** Reports the waiting job as cancelled if it never gets to run. */
  private var pendingCancelled: (() -> Unit)? = null

  /** No "transcript ready" notification while the user is looking at the app. */
  @Volatile
  var appVisible = false

  val transcripts = TranscriptStore(File(appContext.filesDir, "transcripts"))

  private var lastJobId = 0L

  @Volatile
  private var latestSnapshot: FileTranscriptionSnapshot? = null

  fun isRunning(): Boolean = running.get()

  fun getLatestSnapshot(): FileTranscriptionSnapshot? = latestSnapshot

  fun clearLatestSnapshot(): Boolean {
    if (running.get()) return false
    latestSnapshot = null
    return true
  }

  /** Text recognized so far is kept as an unfinished transcript, unless [discard] is set. */
  fun cancel(discard: Boolean = false) {
    synchronized(lock) {
      pendingLaunch = null
      pendingCancelled?.invoke()
      pendingCancelled = null
      if (!running.get()) return
      discardText = discard
      cancelled.set(true)
    }
  }

  /** Returns the job's id. Right after [cancel], the new job waits for the old one to stop. */
  fun start(
    uriString: String,
    engineIdOverride: String?,
    languageOverride: String?,
    packFileOverride: String?,
    listener: FileTranscriptionListener
  ): String {
    synchronized(lock) {
      // Also keeps ids unique when two jobs start within the same millisecond.
      val jobId = maxOf(System.currentTimeMillis(), lastJobId + 1).also { lastJobId = it }.toString()
      val job = {
        launch(jobId, uriString, engineIdOverride, languageOverride, packFileOverride, listener)
      }
      if (!running.get()) {
        job()
      } else if (cancelled.get()) {
        pendingLaunch = job
        pendingCancelled = { listener.onUpdate(cancelledBeforeStart(jobId, uriString)) }
      } else {
        throw IllegalStateException("Another audio file is already being transcribed.")
      }
      return jobId
    }
  }

  private fun cancelledBeforeStart(jobId: String, uri: String) = FileTranscriptionUpdate(
    jobId = jobId,
    state = "cancelled",
    saved = false,
    uri = uri,
    fileName = "",
    sizeBytes = -1L,
    progress = 0.0,
    decodedSeconds = 0.0,
    totalSeconds = 0.0,
    etaSeconds = -1.0,
    speedX = 0.0,
    wordsPerSecond = 0.0,
    wordCount = 0,
    detectedLanguage = "",
    engineUsed = "",
    newSegments = emptyList(),
    totalSegments = 0
  )

  /** Call with [lock] held. */
  private fun launch(
    jobId: String,
    uriString: String,
    engineIdOverride: String?,
    languageOverride: String?,
    packFileOverride: String?,
    listener: FileTranscriptionListener
  ) {
    running.set(true)
    cancelled.set(false)
    discardText = false
    engine.setFileBusy(true)

    engine.postToEngineThread {
      var meta: AudioFileMetadata? = null
      // Shared state preserved on partial failure so transcribed text is never lost.
      val allSegments = mutableListOf<FileTranscriptSegment>()
      var emittedCount = 0
      var lastProgress = 0.0
      var lastDecodedSec = 0.0
      var lastTotalSec = -1.0
      var lastSpeedX = 0.0
      var lastWps = 0.0
      var lastWordCount = 0
      var lastDetectedLang = ""
      var lastEngineUsed = DictationSettings.ENGINE_TINYASR

      fun publishUpdate(
        state: String,
        progress: Double,
        decodedSec: Double,
        totalSec: Double,
        eta: Double,
        speedX: Double,
        wps: Double,
        wordCount: Int,
        detectedLang: String,
        engineUsed: String,
        error: String? = null
      ) {
        lastProgress = progress
        lastDecodedSec = decodedSec
        lastTotalSec = totalSec
        lastSpeedX = speedX
        lastWps = wps
        lastWordCount = wordCount
        lastDetectedLang = detectedLang
        lastEngineUsed = engineUsed

        val delta = if (emittedCount < allSegments.size) {
          allSegments.subList(emittedCount, allSegments.size).toList()
        } else {
          emptyList()
        }
        emittedCount = allSegments.size

        val displayName = meta?.displayName ?: "audio"
        val sizeBytes = meta?.sizeBytes ?: -1L
        val saved = state != "running" && saveTranscript(
          TranscriptInfo(
            id = jobId,
            fileName = displayName,
            createdAt = System.currentTimeMillis(),
            durationSeconds = if (state == "done" && totalSec > 0.0) totalSec else decodedSec,
            languages = TranscriptStore.languagesOf(allSegments),
            engineUsed = engineUsed,
            complete = state == "done"
          ),
          allSegments
        )
        latestSnapshot = FileTranscriptionSnapshot(
          jobId = jobId,
          state = state,
          uri = uriString,
          fileName = displayName,
          sizeBytes = sizeBytes,
          progress = progress,
          decodedSeconds = decodedSec,
          totalSeconds = totalSec,
          etaSeconds = eta,
          speedX = speedX,
          wordsPerSecond = wps,
          wordCount = wordCount,
          detectedLanguage = detectedLang,
          engineUsed = engineUsed,
          segments = allSegments.toList(),
          error = error
        )

        listener.onUpdate(
          FileTranscriptionUpdate(
            jobId = jobId,
            state = state,
            saved = saved,
            uri = uriString,
            fileName = displayName,
            sizeBytes = sizeBytes,
            progress = progress,
            decodedSeconds = decodedSec,
            totalSeconds = totalSec,
            etaSeconds = eta,
            speedX = speedX,
            wordsPerSecond = wps,
            wordCount = wordCount,
            detectedLanguage = detectedLang,
            engineUsed = engineUsed,
            newSegments = delta,
            totalSegments = allSegments.size,
            error = error
          )
        )
        if (!appVisible && (state == "done" || state == "error")) {
          AudioTranscriptionService.notifyFinished(
            appContext, displayName, jobId.takeIf { saved }, failed = state == "error"
          )
        }
      }

      try {
        if (engine.isLiveListening()) {
          throw IllegalStateException("Stop live dictation before transcribing an audio file.")
        }

        val uri = Uri.parse(uriString)
        meta = AudioFileDecoder.inspect(appContext, uri)
        lastTotalSec = meta.durationSeconds
        val settings = DictationSettings.load(appContext)
        val requestedLang = (languageOverride ?: settings.activeLanguage).trim()
        val requestedEngine = when {
          !engineIdOverride.isNullOrBlank() && engineIdOverride != DictationSettings.ENGINE_AUTO -> engineIdOverride
          settings.fileEngine != DictationSettings.ENGINE_AUTO -> settings.fileEngine
          else -> settings.activeEngine
        }

        AudioTranscriptionService.startOrUpdate(
          appContext,
          "Transcribing ${meta.displayName}",
          "Preparing offline speech engine…",
          -1
        )

        val sherpaSpec = SherpaCatalogNative.find(requestedEngine)
        val preferredCodes = settings.preferredLanguages.mapNotNull { key ->
          key.substringAfter(':', "").trim().takeIf { it.isNotEmpty() }
        }
        val useSherpa = sherpaSpec != null &&
          engine.modelManager.hasSherpaModel(sherpaSpec.id) &&
          SherpaCatalogNative.supportsRequest(sherpaSpec, requestedLang, preferredCodes)

        if (useSherpa) {
          runSherpaFileTranscription(uri, meta, sherpaSpec!!, requestedLang, allSegments, ::publishUpdate)
        } else {
          runTinyAsrFileTranscription(
            uri,
            meta,
            settings,
            requestedLang,
            packFileOverride,
            allSegments,
            ::publishUpdate
          )
        }
      } catch (t: Throwable) {
        Log.e(TAG, "File transcription failed", t)
        val finalState = if (cancelled.get()) "cancelled" else "error"
        publishUpdate(
          state = finalState,
          progress = lastProgress,
          decodedSec = lastDecodedSec,
          totalSec = if (lastTotalSec > 0.0) lastTotalSec else lastDecodedSec,
          eta = -1.0,
          speedX = lastSpeedX,
          wps = lastWps,
          wordCount = lastWordCount,
          detectedLang = lastDetectedLang,
          engineUsed = lastEngineUsed,
          error = if (cancelled.get()) null else (t.message ?: "Could not transcribe audio file.")
        )
      } finally {
        AudioTranscriptionService.stop(appContext)
        engine.scheduleIdleUnloadFromFileLocked()
        synchronized(lock) {
          engine.setFileBusy(false)
          running.set(false)
          val next = pendingLaunch
          pendingLaunch = null
          pendingCancelled = null
          next?.invoke()
        }
      }
    }
  }

  private fun saveTranscript(info: TranscriptInfo, segments: List<FileTranscriptSegment>): Boolean {
    if (discardText || segments.isEmpty()) return false
    return try {
      transcripts.save(info, segments)
      true
    } catch (t: Throwable) {
      Log.e(TAG, "Could not save the transcript", t)
      false
    }
  }

  private fun runTinyAsrFileTranscription(
    uri: Uri,
    meta: AudioFileMetadata,
    settings: DictationSettings,
    requestedLang: String,
    packFileOverride: String?,
    allSegments: MutableList<FileTranscriptSegment>,
    publishUpdate: (
      state: String,
      progress: Double,
      decodedSec: Double,
      totalSec: Double,
      eta: Double,
      speedX: Double,
      wps: Double,
      wordCount: Int,
      detectedLang: String,
      engineUsed: String,
      error: String?
    ) -> Unit
  ) {
    val installedPacks = engine.modelManager.listInstalledModels()
      .map { it.fileName }
      .filter { it.endsWith(".tzf") }
    if (installedPacks.isEmpty()) {
      throw IllegalStateException("No TinyASR language pack is downloaded yet.")
    }

    val isAuto = requestedLang.equals(DictationSettings.LANG_AUTO, ignoreCase = true)
    val candidates = ModelCatalogNative.resolveAutoCandidates(installedPacks, settings.preferredLanguages)
    val useLid = isAuto && candidates.size > 1 && engine.modelManager.hasLid()
    val lidPtr = if (useLid) engine.ensureLidForFileLocked() else 0L
    val candidateCsv = candidates.map { it.code }.distinct().joinToString(",")

    var activeChoice: LanguageChoice? = if (!useLid) {
      if (isAuto) {
        AutoDetectPolicy.fallbackCandidate(candidates, settings.lastDetectedLanguage, settings.activePackFile)
      } else {
        val requestedPack = packFileOverride ?: settings.activePackFile
        val pack = if (engine.modelManager.hasModel(requestedPack)) {
          requestedPack
        } else {
          ModelCatalogNative.findBestInstalledMatch(requestedLang, installedPacks)?.packFile
            ?: installedPacks.first()
        }
        LanguageChoice(pack, requestedLang, ModelCatalogNative.labelFor(requestedLang))
      }
    } else {
      null
    }

    var filePtr = 0L
    var activeLangCode = ""
    var wordCount = 0
    val startedAtMs = SystemClock.elapsedRealtime()
    var lastEmitAtMs = 0L
    var timeOffsetSec = 0.0

    fun openFileSession(choice: LanguageChoice) {
      if (filePtr != 0L) {
        TinyAsrNative.nativeFileFree(filePtr)
        filePtr = 0L
      }
      val modelPtr = engine.ensureTinyPackForFileLocked(choice.packFile, settings.enableParagraphs)
      val resolved = engine.resolveLanguageForLoadedTinyPackLocked(choice.packFile, choice.code)
      val ptr = TinyAsrNative.nativeFileNew(modelPtr, resolved, settings.beamWidth)
      if (ptr == 0L) {
        throw IllegalStateException("Failed to initialize file transcription for '$resolved'.")
      }
      if (settings.customWords.isNotBlank()) {
        TinyAsrNative.nativeFileSetContext(ptr, settings.customWords.trim(), null, null, 1.5f)
      }
      filePtr = ptr
      activeChoice = choice
      activeLangCode = resolved
    }

    fun drainPieces() {
      if (filePtr == 0L) return
      while (true) {
        val pieceJson = TinyAsrNative.nativeFileNext(filePtr) ?: break
        val words = TranscriptAssembler.parseWordArray(JSONArray(pieceJson))
        if (words.isEmpty()) continue
        val pieceText = TranscriptAssembler.formatWords(words).trim()
        if (pieceText.isEmpty()) continue

        val start = words.first().start + timeOffsetSec
        val end = words.last().end + timeOffsetSec
        allSegments.add(FileTranscriptSegment(start, end, pieceText, activeLangCode))
        wordCount += countWords(pieceText)
      }
    }

    fun emitProgress(decodedSec: Double, forceState: String = "running") {
      val now = SystemClock.elapsedRealtime()
      if (forceState == "running" && now - lastEmitAtMs < EMIT_INTERVAL_MS) return
      lastEmitAtMs = now

      val elapsedSec = ((now - startedAtMs).coerceAtLeast(1L)) / 1000.0
      val speedX = if (decodedSec > 0.0) decodedSec / elapsedSec else 0.0
      val wps = wordCount.toDouble() / elapsedSec
      val totalSec = meta.durationSeconds
      val progress = when {
        forceState == "done" -> 1.0
        totalSec > 0.0 -> (decodedSec / totalSec).coerceIn(0.0, 0.99)
        filePtr != 0L -> TinyAsrNative.nativeFileProgress(filePtr).toDouble().coerceIn(0.0, 0.99)
        else -> 0.0
      }
      val eta = if (forceState == "done") {
        0.0
      } else if (totalSec > 0.0 && speedX > 0.05) {
        ((totalSec - decodedSec).coerceAtLeast(0.0)) / speedX
      } else {
        -1.0
      }

      if (forceState == "running") {
        val pct = (progress * 100).toInt().coerceIn(0, 99)
        val detail = progressText(pct, eta)
        AudioTranscriptionService.startOrUpdate(
          appContext,
          "Transcribing ${meta.displayName}",
          detail,
          pct
        )
      }

      publishUpdate(
        forceState,
        progress,
        decodedSec,
        if (totalSec > 0.0) totalSec else decodedSec,
        eta,
        speedX,
        wps,
        wordCount,
        activeLangCode,
        DictationSettings.ENGINE_TINYASR,
        null
      )
    }

    try {
      if (activeChoice != null) {
        openFileSession(activeChoice!!)
      }

      val initialLidBuffer = ArrayList<FloatArray>()
      var initialLidSamples = 0
      val holdbackBuffer = ArrayList<FloatArray>()
      var holdbackSamples = 0
      var holdbackStartSec = 0.0

      fun flushHoldbackWindow(currentDecodedSec: Double, checkLanguage: Boolean) {
        if (holdbackBuffer.isEmpty()) return
        val active = activeChoice
        if (checkLanguage && useLid && settings.autoSwitchLanguageMidDictation && active != null) {
          val flat = concatChunks(holdbackBuffer)
          val speech = TinyAsrNative.nativeLidSpeechSamples(lidPtr, flat, flat.size)
          if (speech >= AutoDetectPolicy.FILE_MIN_SPEECH_SAMPLES) {
            val raw = TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, candidateCsv)
            val pred = AutoDetectPolicy.parseRawResult(raw)
            val nextChoice = AutoDetectPolicy.decideFileSegment(
              pred,
              previous = active,
              candidates = candidates,
              speechSamples = speech,
              activePackFile = settings.activePackFile
            )
            if (nextChoice.code != active.code || nextChoice.packFile != active.packFile) {
              Log.i(TAG, "Mid-file language switch: ${active.code} -> ${nextChoice.code} at ${holdbackStartSec}s")
              if (filePtr != 0L) {
                TinyAsrNative.nativeFileFinish(filePtr)
                drainPieces()
              }
              timeOffsetSec = holdbackStartSec
              openFileSession(nextChoice)
            }
          }
        }
        if (filePtr != 0L) {
          for (c in holdbackBuffer) {
            TinyAsrNative.nativeFilePush(filePtr, c, c.size)
            drainPieces()
          }
        }
        holdbackBuffer.clear()
        holdbackSamples = 0
        holdbackStartSec = currentDecodedSec
      }

      val totalDecoded = AudioFileDecoder.decodeStreaming(
        context = appContext,
        uri = uri,
        isCancelled = { cancelled.get() }
      ) { chunk, decodedSec ->
        if (filePtr == 0L && useLid) {
          initialLidBuffer.add(chunk)
          initialLidSamples += chunk.size
          if (initialLidSamples >= FILE_INITIAL_LID_SAMPLES) {
            val flat = concatChunks(initialLidBuffer)
            val speech = TinyAsrNative.nativeLidSpeechSamples(lidPtr, flat, flat.size)
            if (speech >= AutoDetectPolicy.FILE_MIN_SPEECH_SAMPLES || initialLidSamples >= FILE_MAX_INITIAL_LID_SAMPLES) {
              val raw = TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, candidateCsv)
              val pred = AutoDetectPolicy.parseRawResult(raw)
              val picked = AutoDetectPolicy.decideFileSegment(
                pred,
                previous = null,
                candidates = candidates,
                speechSamples = if (speech >= 0) speech else flat.size,
                activePackFile = settings.activePackFile
              )
              openFileSession(picked)
              for (c in initialLidBuffer) {
                TinyAsrNative.nativeFilePush(filePtr, c, c.size)
                drainPieces()
              }
              initialLidBuffer.clear()
              initialLidSamples = 0
              holdbackStartSec = decodedSec
            }
          }
          emitProgress(decodedSec)
          return@decodeStreaming
        }

        if (useLid && settings.autoSwitchLanguageMidDictation && activeChoice != null) {
          // Hold back each window until LID checks it so a language change is pushed to the
          // new language's session instead of polluting the transcript with old-language text.
          if (holdbackBuffer.isEmpty()) {
            holdbackStartSec = (decodedSec - (chunk.size.toDouble() / 16_000.0)).coerceAtLeast(0.0)
          }
          holdbackBuffer.add(chunk)
          holdbackSamples += chunk.size
          if (holdbackSamples >= FILE_RESCAN_INTERVAL_SAMPLES) {
            flushHoldbackWindow(decodedSec, checkLanguage = true)
          }
        } else {
          TinyAsrNative.nativeFilePush(filePtr, chunk, chunk.size)
          drainPieces()
        }

        emitProgress(decodedSec)
      }

      if (cancelled.get()) {
        emitProgress(totalDecoded, forceState = "cancelled")
        return
      }

      if (filePtr == 0L && initialLidBuffer.isNotEmpty()) {
        val flat = concatChunks(initialLidBuffer)
        val raw = if (lidPtr != 0L) TinyAsrNative.nativeLidDetect(lidPtr, flat, flat.size, candidateCsv) else null
        val pred = AutoDetectPolicy.parseRawResult(raw)
        val picked = AutoDetectPolicy.decideFileSegment(
          pred,
          previous = null,
          candidates = candidates,
          speechSamples = flat.size,
          activePackFile = settings.activePackFile
        )
        openFileSession(picked)
        for (c in initialLidBuffer) {
          TinyAsrNative.nativeFilePush(filePtr, c, c.size)
          drainPieces()
        }
        initialLidBuffer.clear()
      }

      flushHoldbackWindow(totalDecoded, checkLanguage = true)

      if (filePtr != 0L) {
        TinyAsrNative.nativeFileFinish(filePtr)
        drainPieces()
      }
      emitProgress(totalDecoded, forceState = "done")
    } finally {
      if (filePtr != 0L) {
        TinyAsrNative.nativeFileFree(filePtr)
        filePtr = 0L
      }
    }
  }

  private fun runSherpaFileTranscription(
    uri: Uri,
    meta: AudioFileMetadata,
    spec: SherpaModelSpec,
    requestedLang: String,
    allSegments: MutableList<FileTranscriptSegment>,
    publishUpdate: (
      state: String,
      progress: Double,
      decodedSec: Double,
      totalSec: Double,
      eta: Double,
      speedX: Double,
      wps: Double,
      wordCount: Int,
      detectedLang: String,
      engineUsed: String,
      error: String?
    ) -> Unit
  ) {
    engine.ensureSherpaForFileLocked(spec, requestedLang)
    val vad = engine.sherpaBackend.ensureVad(maxSpeechDurationSec = 18.0f, minSilenceDurationSec = 0.5f)
    vad.reset()

    var wordCount = 0
    var detectedLang = if (spec.languages.size == 1 && spec.languages[0] != "*") spec.languages[0] else ""
    val startedAtMs = SystemClock.elapsedRealtime()
    var lastEmitAtMs = 0L
    val pending = ArrayList<Float>(SherpaOnnxBackend.VAD_WINDOW_SIZE * 4)

    fun drainVadSegments() {
      while (!vad.empty() && !cancelled.get()) {
        val seg = vad.front()
        vad.pop()
        if (seg.samples.size < 1_600) continue
        val out = engine.sherpaBackend.decodeSegment(seg.samples)
        if (!out.detectedLanguage.isNullOrBlank()) {
          detectedLang = out.detectedLanguage
        }
        if (out.text.isNotEmpty()) {
          val startSec = seg.start.toDouble() / 16_000.0
          val endSec = startSec + (seg.samples.size.toDouble() / 16_000.0)
          allSegments.add(FileTranscriptSegment(startSec, endSec, out.text, detectedLang))
          wordCount += countWords(out.text)
        }
      }
    }

    fun emitProgress(decodedSec: Double, forceState: String = "running") {
      val now = SystemClock.elapsedRealtime()
      if (forceState == "running" && now - lastEmitAtMs < EMIT_INTERVAL_MS) return
      lastEmitAtMs = now

      val elapsedSec = ((now - startedAtMs).coerceAtLeast(1L)) / 1000.0
      val speedX = if (decodedSec > 0.0) decodedSec / elapsedSec else 0.0
      val wps = wordCount.toDouble() / elapsedSec
      val totalSec = meta.durationSeconds
      val progress = when {
        forceState == "done" -> 1.0
        totalSec > 0.0 -> (decodedSec / totalSec).coerceIn(0.0, 0.99)
        else -> 0.0
      }
      val eta = if (forceState == "done") {
        0.0
      } else if (totalSec > 0.0 && speedX > 0.05) {
        ((totalSec - decodedSec).coerceAtLeast(0.0)) / speedX
      } else {
        -1.0
      }

      if (forceState == "running") {
        val pct = (progress * 100).toInt().coerceIn(0, 99)
        val detail = progressText(pct, eta)
        AudioTranscriptionService.startOrUpdate(
          appContext,
          "Transcribing ${meta.displayName}",
          detail,
          pct
        )
      }

      publishUpdate(
        forceState,
        progress,
        decodedSec,
        if (totalSec > 0.0) totalSec else decodedSec,
        eta,
        speedX,
        wps,
        wordCount,
        detectedLang,
        spec.id,
        null
      )
    }

    val totalDecoded = AudioFileDecoder.decodeStreaming(
      context = appContext,
      uri = uri,
      isCancelled = { cancelled.get() }
    ) { chunk, decodedSec ->
      for (s in chunk) pending.add(s)
      while (pending.size >= SherpaOnnxBackend.VAD_WINDOW_SIZE && !cancelled.get()) {
        val win = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE) { pending[it] }
        pending.subList(0, SherpaOnnxBackend.VAD_WINDOW_SIZE).clear()
        vad.acceptWaveform(win)
        drainVadSegments()
      }
      emitProgress(decodedSec)
    }

    if (cancelled.get()) {
      vad.reset()
      emitProgress(totalDecoded, forceState = "cancelled")
      return
    }

    if (pending.isNotEmpty()) {
      val tail = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE) {
        if (it < pending.size) pending[it] else 0f
      }
      vad.acceptWaveform(tail)
      pending.clear()
    }
    vad.flush()
    drainVadSegments()
    vad.reset()

    emitProgress(totalDecoded, forceState = "done")
  }

  private fun progressText(percent: Int, etaSeconds: Double): String = when {
    etaSeconds < 0.0 -> "$percent%"
    etaSeconds < 60.0 -> "$percent% · less than a minute left"
    else -> {
      val minutes = kotlin.math.ceil(etaSeconds / 60.0).toInt()
      val left = if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
      "$percent% · about $left left"
    }
  }

  private fun concatChunks(chunks: List<FloatArray>): FloatArray {
    val total = chunks.sumOf { it.size }
    val out = FloatArray(total)
    var pos = 0
    for (c in chunks) {
      System.arraycopy(c, 0, out, pos, c.size)
      pos += c.size
    }
    return out
  }

  private fun countWords(text: String): Int =
    text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

  companion object {
    private const val TAG = "FileTranscriber"
    private const val EMIT_INTERVAL_MS = 250L
    private const val FILE_INITIAL_LID_SAMPLES = 16_000 * 5
    private const val FILE_MAX_INITIAL_LID_SAMPLES = 16_000 * 12
    private const val FILE_RESCAN_INTERVAL_SAMPLES = 16_000 * 8

    @Volatile
    private var instance: FileTranscriber? = null

    fun getInstance(context: Context): FileTranscriber {
      return instance ?: synchronized(this) {
        instance ?: FileTranscriber(context.applicationContext).also { instance = it }
      }
    }
  }
}
