package expo.modules.tinyasr.file

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import expo.modules.tinyasr.engine.AutoDetectPolicy
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.FloatRingBuffer
import expo.modules.tinyasr.engine.Hinglish
import expo.modules.tinyasr.engine.LanguageChoice
import expo.modules.tinyasr.engine.ModelCatalogNative
import expo.modules.tinyasr.engine.SherpaCatalogNative
import expo.modules.tinyasr.engine.SherpaModelSpec
import expo.modules.tinyasr.engine.SherpaOnnxBackend
import expo.modules.tinyasr.engine.TinyAsrEngine
import expo.modules.tinyasr.engine.TinyAsrNative
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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
 * Unlimited-length offline audio file transcriber supporting both TinyASR (several pieces of the
 * recording at the same time) and Sherpa-ONNX (Silero VAD segmented decoding).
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
      var lastCheckpointAtMs = SystemClock.elapsedRealtime()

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
        val nowMs = SystemClock.elapsedRealtime()
        val shouldCheckpoint = state == "running" &&
          allSegments.isNotEmpty() &&
          nowMs - lastCheckpointAtMs >= CHECKPOINT_INTERVAL_MS
        if (shouldCheckpoint) {
          lastCheckpointAtMs = nowMs
          saveTranscript(
            TranscriptInfo(
              id = jobId,
              fileName = displayName,
              createdAt = System.currentTimeMillis(),
              durationSeconds = decodedSec,
              languages = TranscriptStore.languagesOf(allSegments),
              engineUsed = engineUsed,
              complete = false
            ),
            allSegments
          )
        }
        if (state != "running" && discardText) {
          // Remove any earlier periodic checkpoint if this run was cancelled to restart cleanly.
          try {
            transcripts.delete(jobId)
          } catch (_: Throwable) {
          }
        }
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
          runSherpaFileTranscription(uri, meta, sherpaSpec!!, requestedLang, settings, allSegments, ::publishUpdate)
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

    val activeChoice: LanguageChoice? = if (!useLid) {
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

    val totalSec = meta.durationSeconds
    val fastCores = engine.fastCoreCount()
    // Short recordings are quicker as one piece that uses several cores itself.
    val workerCount = if (totalSec in 0.0..MIN_PARALLEL_SECONDS) 1 else fastCores.coerceIn(1, MAX_WORKERS)
    val parallel = workerCount > 1

    val startedAtMs = SystemClock.elapsedRealtime()
    val samplesDone = AtomicLong()
    val stopped = AtomicBoolean(false)
    var lastEmitAtMs = 0L
    var wordCount = 0
    var languageCode = ""
    var writtenUntilSec = 0.0
    var gap = false

    fun emitProgress(forceState: String = "running", doneSec: Double = samplesDone.get() / 16_000.0) {
      val now = SystemClock.elapsedRealtime()
      if (forceState == "running" && now - lastEmitAtMs < EMIT_INTERVAL_MS) return
      lastEmitAtMs = now

      val elapsedSec = (now - startedAtMs).coerceAtLeast(1L) / 1000.0
      val speedX = samplesDone.get() / 16_000.0 / elapsedSec
      val progress = when {
        forceState == "done" -> 1.0
        totalSec > 0.0 -> (doneSec / totalSec).coerceIn(0.0, 0.99)
        else -> 0.0
      }
      val eta = when {
        forceState == "done" -> 0.0
        totalSec > 0.0 && speedX > 0.05 -> (totalSec - doneSec).coerceAtLeast(0.0) / speedX
        else -> -1.0
      }
      if (forceState == "running") {
        val pct = (progress * 100).toInt().coerceIn(0, 99)
        AudioTranscriptionService.startOrUpdate(
          appContext,
          "Transcribing ${meta.displayName}",
          progressText(pct, eta),
          pct
        )
      }
      publishUpdate(
        forceState,
        progress,
        doneSec,
        if (totalSec > 0.0) totalSec else doneSec,
        eta,
        speedX,
        wordCount / elapsedSec,
        wordCount,
        languageCode,
        DictationSettings.ENGINE_TINYASR,
        null
      )
    }

    val recognizer = PieceRecognizer(
      beamWidth = settings.beamWidth,
      customWords = settings.customWords,
      hinglish = settings.hinglish,
      isStopped = { stopped.get() || cancelled.get() },
      onAudioDone = { samplesDone.addAndGet(it.toLong()) }
    )
    val workers = OrderedWorkers<RecognizedPiece>(
      workers = workerCount,
      onThreadStart = { if (parallel) TinyAsrNative.nativePinToFastCores() },
      onResult = { result ->
        // After cancelling, later pieces may be further along than this one. Keep the text without gaps.
        if (!gap) {
          allSegments.addAll(result.segments)
          wordCount += result.segments.sumOf { countWords(it.text) }
          languageCode = result.segments.lastOrNull()?.language ?: languageCode
          if (result.complete) {
            writtenUntilSec = result.piece.endSample / 16_000.0
          } else {
            gap = true
            result.segments.lastOrNull()?.let { writtenUntilSec = it.end }
          }
        }
      },
      onWait = { emitProgress() }
    )

    try {
      val models = HashMap<String, Long>()

      fun load(choice: LanguageChoice) {
        if (models.containsKey(choice.packFile)) return
        if (engine.fileTinyPackNeedsRoomLocked(choice.packFile)) {
          // Makes room by freeing a model that running work may still use.
          workers.finish()
          models.clear()
        }
        val ptr = engine.ensureTinyPackForFileLocked(choice.packFile, settings.enableParagraphs)
        // Pieces side by side are faster than several cores on one piece, and give the same text.
        if (parallel) TinyAsrNative.nativeSetThreads(ptr, 1)
        models[choice.packFile] = ptr
      }

      fun loaded(choice: LanguageChoice) = models[choice.packFile]?.let {
        LoadedLanguage(it, engine.resolveLanguageForLoadedTinyPackLocked(choice.packFile, choice.code))
      }

      fun submit(piece: AudioPiece) {
        load(piece.choice)
        val language = checkNotNull(loaded(piece.choice))
        val others = HashMap<String, LoadedLanguage>()
        for (heard in piece.spans.mapNotNull { it.heard }.distinct()) {
          if (heard != piece.choice) loaded(heard)?.let { others[heard.code] = it }
        }
        workers.add { recognizer.recognize(piece, language, others) }
      }

      val builder = PieceBuilder(
        targetSeconds = PieceBuilder.targetSeconds(totalSec, workerCount),
        shortPieces = workerCount
      )
      // Spans from before the first language is known.
      val undecided = ArrayList<AudioSpan>()
      var current = activeChoice
      val fixed = current != null

      fun handleSingleSpan(span: AudioSpan, precomputed: AutoDetectPolicy.LidAnalysis? = null) {
        val known = current
        if (known != null && (fixed || !settings.autoSwitchLanguageMidDictation)) {
          builder.add(SpokenSpan(span, known)).forEach(::submit)
          return
        }
        val analysis = precomputed ?: if (lidPtr != 0L) {
          engine.analyzeLidForFile(span.pcm, candidateCsv, exact = true)
        } else {
          null
        }
        val speech = analysis?.speechSamples ?: span.pcm.size
        val prediction = if (speech >= AutoDetectPolicy.FILE_MIN_CHECK_SAMPLES) {
          analysis?.topPrediction(candidates)
        } else {
          null
        }
        val heard = AutoDetectPolicy.matchCandidate(prediction?.code, candidates)
        if (known == null) {
          undecided.add(span)
          val sure = heard != null && prediction != null &&
            prediction.probability >= AutoDetectPolicy.FILE_FIRST_CONFIDENCE_THRESHOLD
          if (!sure && undecided.sumOf { it.pcm.size } < FILE_MAX_UNDECIDED_SAMPLES) return
        }
        val choice = AutoDetectPolicy.decideFileSegment(
          prediction,
          previous = known,
          candidates = candidates,
          speechSamples = speech,
          activePackFile = settings.activePackFile
        )
        current = choice
        if (known == null) {
          undecided.forEach { builder.add(SpokenSpan(it, choice)).forEach(::submit) }
          undecided.clear()
        } else {
          builder.add(SpokenSpan(span, choice, heard, speech)).forEach(::submit)
        }
      }

      fun handle(span: AudioSpan) {
        val known = current
        if (known != null && (fixed || !settings.autoSwitchLanguageMidDictation)) {
          builder.add(SpokenSpan(span, known)).forEach(::submit)
          return
        }
        val analysis = if (lidPtr != 0L) {
          engine.analyzeLidForFile(span.pcm, candidateCsv, exact = true)
        } else {
          null
        }
        // Only check halves of long continuous spans (>3.5s) when whole-span confidence is diluted,
        // so monolingual spans incur zero extra LID calls.
        val wholeTop = analysis?.topTwo(candidates)
        val wholeP1 = wholeTop?.first?.second ?: 0f
        val wholeP2 = wholeTop?.second?.second ?: 0f
        val looksMixed = wholeP1 < SUB_SPAN_MONO_CONFIDENCE || wholeP2 >= SUB_SPAN_RIVAL_THRESHOLD
        if (lidPtr != 0L && !fixed && settings.autoSwitchLanguageMidDictation &&
          span.pcm.size >= SUB_SPAN_MIN_SAMPLES && looksMixed
        ) {
          val mid = span.pcm.size / 2
          val firstHalf = engine.analyzeLidForFile(span.pcm.copyOfRange(0, mid), candidateCsv, exact = false)
          val secondHalf = engine.analyzeLidForFile(span.pcm.copyOfRange(mid, span.pcm.size), candidateCsv, exact = false)
          val top1 = firstHalf?.takeIf { it.speechSamples >= AutoDetectPolicy.FILE_MIN_CHECK_SAMPLES }
            ?.topPrediction(candidates)
          val top2 = secondHalf?.takeIf { it.speechSamples >= AutoDetectPolicy.FILE_MIN_CHECK_SAMPLES }
            ?.topPrediction(candidates)
          if (top1 != null && top2 != null &&
            !top1.code.equals(top2.code, ignoreCase = true) &&
            top1.probability >= SUB_SPAN_SPLIT_CONFIDENCE &&
            top2.probability >= SUB_SPAN_SPLIT_CONFIDENCE
          ) {
            val split = SpeechSplitter.splitAtQuietest(span)
            if (split != null) {
              handleSingleSpan(split.first)
              handleSingleSpan(split.second)
              return
            }
          }
        }
        handleSingleSpan(span, precomputed = analysis)
      }

      val splitter = SpeechSplitter()
      var totalDecoded = 0.0
      var unreadable: IOException? = null
      try {
        totalDecoded = AudioFileDecoder.decodeStreaming(
          context = appContext,
          uri = uri,
          isCancelled = { cancelled.get() }
        ) { chunk, _ ->
          splitter.push(chunk).forEach(::handle)
          workers.deliverFinished()
          emitProgress()
        }
      } catch (e: IOException) {
        // Damaged partway: still write down everything before that.
        unreadable = e
      }

      if (!cancelled.get()) {
        splitter.finish()?.let(::handle)
        if (undecided.isNotEmpty()) {
          val choice = AutoDetectPolicy.fallbackCandidate(
            candidates, settings.lastDetectedLanguage, settings.activePackFile
          )
          undecided.forEach { builder.add(SpokenSpan(it, choice)).forEach(::submit) }
        }
        builder.take()?.let(::submit)
      }
      workers.finish()

      if (cancelled.get()) {
        emitProgress("cancelled", writtenUntilSec)
      } else if (unreadable != null) {
        lastEmitAtMs = 0L
        emitProgress(doneSec = writtenUntilSec)
        throw unreadable
      } else {
        emitProgress("done", totalDecoded)
      }
    } finally {
      stopped.set(true)
      workers.close()
      if (parallel) engine.restoreTinyPackThreadsLocked()
    }
  }

  private fun runSherpaFileTranscription(
    uri: Uri,
    meta: AudioFileMetadata,
    spec: SherpaModelSpec,
    requestedLang: String,
    settings: DictationSettings,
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
    val pending = FloatRingBuffer(SherpaOnnxBackend.VAD_WINDOW_SIZE * 4)
    val vadWindow = FloatArray(SherpaOnnxBackend.VAD_WINDOW_SIZE)

    fun drainVadSegments() {
      while (!vad.empty() && !cancelled.get()) {
        val seg = vad.front()
        vad.pop()
        if (seg.samples.size < 1_600) continue
        val out = engine.sherpaBackend.decodeSegment(seg.samples, settings.customWords)
        if (!out.detectedLanguage.isNullOrBlank()) {
          detectedLang = out.detectedLanguage
        }
        if (out.text.isNotEmpty()) {
          val startSec = seg.start.toDouble() / 16_000.0
          val endSec = startSec + (seg.samples.size.toDouble() / 16_000.0)
          val text = if (Hinglish.isWanted(settings, detectedLang.ifBlank { requestedLang })) {
            Hinglish.romanize(out.text)
          } else {
            out.text
          }
          allSegments.add(FileTranscriptSegment(startSec, endSec, text, detectedLang))
          wordCount += countWords(text)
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
      pending.push(chunk)
      while (pending.size >= SherpaOnnxBackend.VAD_WINDOW_SIZE && !cancelled.get()) {
        pending.pollInto(vadWindow, SherpaOnnxBackend.VAD_WINDOW_SIZE)
        vad.acceptWaveform(vadWindow)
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
      vadWindow.fill(0f)
      pending.pollInto(vadWindow, SherpaOnnxBackend.VAD_WINDOW_SIZE)
      vad.acceptWaveform(vadWindow)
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

  private fun countWords(text: String): Int =
    text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

  companion object {
    private const val TAG = "FileTranscriber"
    private const val EMIT_INTERVAL_MS = 250L
    private const val CHECKPOINT_INTERVAL_MS = 30_000L
    private const val FILE_MAX_UNDECIDED_SAMPLES = 16_000 * 12
    private const val SUB_SPAN_MIN_SAMPLES = 16_000 * 7 / 2 // 3.5 s
    private const val SUB_SPAN_MONO_CONFIDENCE = 0.90f
    private const val SUB_SPAN_RIVAL_THRESHOLD = 0.12f
    private const val SUB_SPAN_SPLIT_CONFIDENCE = 0.72f
    private const val MIN_PARALLEL_SECONDS = 45.0

    /** More cores only make the phone hotter, which slows all of them down. */
    private const val MAX_WORKERS = 4

    @Volatile
    private var instance: FileTranscriber? = null

    fun getInstance(context: Context): FileTranscriber {
      return instance ?: synchronized(this) {
        instance ?: FileTranscriber(context.applicationContext).also { instance = it }
      }
    }
  }
}
