package expo.modules.tinyasr.engine

import android.content.Context
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream

data class InstalledModelInfo(
  val fileName: String,
  val sizeBytes: Long,
  val path: String,
  /** A newer version of this model is available. */
  val outdated: Boolean = false
)

/**
 * Manages uncompressed TinyASR model files in app-internal storage (`filesDir/tinyasr_models`).
 * Handles:
 * - First-launch extraction of bundled `.gz` assets from `assets/tinyasr_models/` (if any)
 * - Resilient multi-mirror HTTPS download + on-the-fly gunzip (GitHub Raw, Hugging Face, jsDelivr)
 *   with automatic failover and atomic temp-file swap
 * - Download cancellation and safe deletion
 */
class ModelManager(context: Context) {
  private val appContext = context.applicationContext
  private val modelsDir = File(appContext.filesDir, "tinyasr_models")
  private val sherpaRootDir = File(appContext.filesDir, "sherpa_models")
  private val activeCancels = ConcurrentHashMap<String, AtomicBoolean>()
  private val preferredMirrorBase = AtomicReference<String?>(null)

  /** Checksum of each downloaded model, to tell when a newer one is available. */
  private val checksums = appContext.getSharedPreferences("model_checksums", Context.MODE_PRIVATE)

  init {
    modelsDir.mkdirs()
    sherpaRootDir.mkdirs()
  }

  fun getModelsDir(): File {
    if (!modelsDir.exists()) modelsDir.mkdirs()
    return modelsDir
  }

  fun getSherpaRootDir(): File {
    if (!sherpaRootDir.exists()) sherpaRootDir.mkdirs()
    return sherpaRootDir
  }

  fun getSherpaModelDir(modelId: String): File = File(getSherpaRootDir(), sanitizeFileName(modelId))

  fun hasSherpaModel(modelId: String): Boolean {
    val spec = SherpaCatalogNative.find(modelId) ?: return false
    val dir = getSherpaModelDir(modelId)
    if (!dir.isDirectory) return false
    return spec.files.all { fileSpec ->
      val f = File(dir, fileSpec.localName)
      f.isFile && f.length() > 1_000L
    }
  }

  fun listInstalledSherpaModels(): List<InstalledModelInfo> {
    val installed = mutableListOf<InstalledModelInfo>()
    for (spec in SherpaCatalogNative.MODELS) {
      if (hasSherpaModel(spec.id)) {
        val dir = getSherpaModelDir(spec.id)
        val total = spec.files.sumOf { File(dir, it.localName).length() }
        installed.add(InstalledModelInfo(spec.id, total, dir.absolutePath))
      }
    }
    return installed
  }

  /** Lists Sherpa models with partial/incomplete files left on disk so the UI can offer Remove/Resume. */
  fun listPartialSherpaModels(): List<InstalledModelInfo> {
    val partial = mutableListOf<InstalledModelInfo>()
    for (spec in SherpaCatalogNative.MODELS) {
      if (hasSherpaModel(spec.id)) continue
      val dir = getSherpaModelDir(spec.id)
      if (!dir.isDirectory) continue
      val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L } ?: continue
      if (files.isNotEmpty()) {
        partial.add(InstalledModelInfo(spec.id, files.sumOf { it.length() }, dir.absolutePath))
      }
    }
    return partial
  }

  fun downloadSherpaModel(
    modelId: String,
    onProgress: (downloadedBytes: Long, totalBytes: Long, progress: Double) -> Unit
  ): InstalledModelInfo {
    val spec = SherpaCatalogNative.find(modelId)
      ?: throw IllegalArgumentException("Unknown Sherpa-ONNX model: $modelId")
    val key = "sherpa:$modelId"
    val cancelFlag = AtomicBoolean(false)
    activeCancels[key]?.set(true)
    activeCancels[key] = cancelFlag

    val dir = getSherpaModelDir(modelId)
    if (!dir.exists()) dir.mkdirs()

    val totalExpected = spec.totalBytes.coerceAtLeast(1L)
    var completedBytes = 0L
    var activeTmp: File? = null

    try {
      for (fileSpec in spec.files) {
        if (cancelFlag.get()) {
          throw DownloadCancelledException("Download cancelled for $modelId")
        }
        val target = File(dir, fileSpec.localName)
        if (target.isFile && target.length() >= (fileSpec.bytes * 95L / 100L).coerceAtLeast(1_000L)) {
          completedBytes += fileSpec.bytes
          val pct = (completedBytes.toDouble() / totalExpected.toDouble()).coerceIn(0.0, 0.99)
          onProgress(completedBytes, totalExpected, pct)
          continue
        }
        val tmp = File(dir, "${fileSpec.localName}.tmp")
        if (tmp.exists() && (tmp.length() <= 0L || tmp.length() > fileSpec.bytes)) {
          tmp.delete()
        }
        activeTmp = tmp

        val url = spec.fileUrl(fileSpec.remoteName)
        Log.i(TAG, "Downloading Sherpa file ${spec.id}/${fileSpec.localName} from $url")
        downloadRawFile(
          displayName = "${spec.id}/${fileSpec.localName}",
          urlString = url,
          expectedBytes = fileSpec.bytes,
          tmpFile = tmp,
          targetFile = target,
          cancelFlag = cancelFlag
        ) { fileRead, _ ->
          val agg = (completedBytes + fileRead).coerceAtMost(totalExpected)
          val pct = (agg.toDouble() / totalExpected.toDouble()).coerceIn(0.0, 0.99)
          onProgress(agg, totalExpected, pct)
        }
        activeTmp = null
        completedBytes += fileSpec.bytes
      }

      val finalSize = spec.files.sumOf { File(dir, it.localName).length() }
      onProgress(totalExpected, totalExpected, 1.0)
      return InstalledModelInfo(spec.id, finalSize, dir.absolutePath)
    } catch (cancelled: DownloadCancelledException) {
      activeTmp?.delete()
      throw cancelled
    } catch (t: Throwable) {
      // Keep partial .tmp on network failure so HTTP Range resume can continue where it stopped.
      throw IllegalStateException(userMessageFor(listOf(t)), t)
    } finally {
      activeCancels.remove(key, cancelFlag)
    }
  }

  fun cancelSherpaDownload(modelId: String): Boolean {
    val flag = activeCancels["sherpa:$modelId"] ?: return false
    flag.set(true)
    return true
  }

  fun deleteSherpaModel(modelId: String): Boolean {
    cancelSherpaDownload(modelId)
    val dir = getSherpaModelDir(modelId)
    return if (dir.exists()) dir.deleteRecursively() else false
  }

  private fun downloadRawFile(
    displayName: String,
    urlString: String,
    expectedBytes: Long,
    tmpFile: File,
    targetFile: File,
    cancelFlag: AtomicBoolean,
    onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
  ) {
    val existingBytes = if (tmpFile.isFile && tmpFile.length() in 1L until expectedBytes) {
      tmpFile.length()
    } else {
      0L
    }
    var connection = openFollowingRedirects(urlString, rangeStart = existingBytes)
    try {
      var code = connection.responseCode
      var resumeOffset = 0L
      if (existingBytes > 0L && code == 206) {
        resumeOffset = existingBytes
        Log.i(TAG, "Resuming $displayName from byte $resumeOffset")
      } else if (existingBytes > 0L && code == 416) {
        connection.disconnect()
        tmpFile.delete()
        connection = openFollowingRedirects(urlString, rangeStart = 0L)
        code = connection.responseCode
      } else if (existingBytes > 0L && code in 200..299) {
        // Server ignored Range and sent the entire file; overwrite from byte 0.
        resumeOffset = 0L
      }
      if (code !in 200..299) {
        throw IllegalStateException("HTTP $code downloading $displayName")
      }
      val remainingLength = connection.contentLengthLong.takeIf { it > 0L }
      val totalLength = when {
        remainingLength != null -> resumeOffset + remainingLength
        expectedBytes > 0L -> expectedBytes
        else -> -1L
      }

      if (resumeOffset > 0L) {
        onProgress(resumeOffset, totalLength)
      }

      val countingStream = CountingInputStream(
        BufferedInputStream(connection.inputStream, 64 * 1024),
        cancelFlag
      ) { bytesRead ->
        onProgress(resumeOffset + bytesRead, totalLength)
      }

      countingStream.use { input ->
        FileOutputStream(tmpFile, resumeOffset > 0L).use { out ->
          val buf = ByteArray(64 * 1024)
          while (true) {
            if (cancelFlag.get()) {
              throw DownloadCancelledException("Download cancelled for $displayName")
            }
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
          }
          out.flush()
          out.fd.sync()
        }
      }

      if (tmpFile.length() < 1_000L) {
        tmpFile.delete()
        throw IllegalStateException("Downloaded file $displayName is unexpectedly small (${tmpFile.length()} bytes)")
      }
      if (targetFile.exists()) targetFile.delete()
      if (!tmpFile.renameTo(targetFile)) {
        throw IllegalStateException("Failed to finalize model file $displayName")
      }
    } finally {
      connection.disconnect()
    }
  }

  fun getModelFile(fileName: String): File = File(getModelsDir(), sanitizeFileName(fileName))

  fun getVadFile(): File = getModelFile(VAD_FILE)
  fun getParaFile(): File = getModelFile(PARA_FILE)
  fun getLidFile(): File = getModelFile(LID_FILE)

  fun hasVad(): Boolean = getVadFile().let { it.exists() && it.length() > 100_000L }
  fun hasPara(): Boolean = getParaFile().let { it.exists() && it.length() > 100_000L }
  fun hasLid(): Boolean = getLidFile().let { it.exists() && it.length() > 100_000L }
  fun hasModel(fileName: String): Boolean =
    getModelFile(fileName).let { it.exists() && it.length() > 1_000_000L }
  fun hasAnySpeechPack(): Boolean =
    listInstalledModels().any { it.fileName.endsWith(".tzf") && it.sizeBytes > 1_000_000L }

  fun listInstalledModels(): List<InstalledModelInfo> {
    val files = getModelsDir().listFiles() ?: return emptyList()
    return files
      .filter { it.isFile && !it.name.endsWith(".tmp") && it.length() > 0L }
      .sortedBy { it.name }
      .map {
        val outdated = ModelFiles.isOutdated(it.name, checksums.getString(it.name, null))
        InstalledModelInfo(it.name, it.length(), it.absolutePath, outdated)
      }
  }

  /**
   * Extracts any bundled model files from `assets/tinyasr_models/` if present.
   */
  fun ensureBundledAssetsExtracted(): List<String> {
    val extracted = mutableListOf<String>()
    val assetFiles = try {
      appContext.assets.list("tinyasr_models") ?: emptyArray()
    } catch (t: Throwable) {
      Log.w(TAG, "No bundled tinyasr_models asset folder: ${t.message}")
      emptyArray()
    }

    for (assetName in assetFiles) {
      val targetName = assetName.removeSuffix(".gz")
      val isKnownModel = targetName.endsWith(".tzf") ||
        targetName.endsWith(".onnx") ||
        targetName.endsWith(".tpar") ||
        targetName.endsWith(".bin")
      if (!isKnownModel) continue

      val targetFile = getModelFile(targetName)
      if (targetFile.exists() && targetFile.length() > 100_000L) continue

      val tmpFile = File(getModelsDir(), "$targetName.tmp")
      try {
        appContext.assets.open("tinyasr_models/$assetName").use { raw ->
          openMaybeGzip(BufferedInputStream(raw, 32 * 1024)).use { decoded ->
            FileOutputStream(tmpFile).use { out ->
              decoded.copyTo(out, 64 * 1024)
              out.fd.sync()
            }
          }
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmpFile.renameTo(targetFile)) {
          throw IllegalStateException("Failed to rename $tmpFile to $targetFile")
        }
        extracted.add(targetName)
        Log.i(TAG, "Extracted bundled asset $assetName -> $targetName (${targetFile.length()} bytes)")
      } catch (t: Throwable) {
        tmpFile.delete()
        Log.e(TAG, "Failed extracting bundled asset $assetName", t)
      }
    }
    return extracted
  }

  /**
   * Downloads `<fileName>.gz` using automatic multi-mirror failover (GitHub Raw -> Hugging Face ->
   * jsDelivr for core files <18 MB), decompresses on the fly into `<fileName>.tmp`, checks it against
   * [ModelFiles], and atomically moves it to `<fileName>`. A model that is already there stays usable
   * until then.
   */
  fun downloadAndDecompress(
    fileName: String,
    expectedCompressedBytes: Long,
    onProgress: (downloadedBytes: Long, totalBytes: Long, progress: Double) -> Unit
  ): InstalledModelInfo {
    val cleanName = sanitizeFileName(fileName)
    val expectedSha256 = requireNotNull(ModelFiles.sha256(cleanName)) { "Unknown model: $cleanName" }
    val cancelFlag = AtomicBoolean(false)
    activeCancels[cleanName]?.set(true)
    activeCancels[cleanName] = cancelFlag

    val targetFile = getModelFile(cleanName)
    val tmpFile = File(getModelsDir(), "$cleanName.tmp")
    val candidateUrls = buildMirrorUrls(
      fileName = cleanName,
      expectedCompressedBytes = expectedCompressedBytes,
      stickyBaseUrl = preferredMirrorBase.get()
    )

    val errors = mutableListOf<Throwable>()

    try {
      for (attemptUrl in candidateUrls) {
        if (cancelFlag.get()) {
          throw DownloadCancelledException("Download cancelled for $cleanName")
        }
        if (tmpFile.exists()) tmpFile.delete()
        try {
          Log.i(TAG, "Downloading $cleanName from $attemptUrl")
          val info = downloadSingleUrl(
            cleanName = cleanName,
            urlString = attemptUrl,
            expectedCompressedBytes = expectedCompressedBytes,
            expectedSha256 = expectedSha256,
            tmpFile = tmpFile,
            targetFile = targetFile,
            cancelFlag = cancelFlag,
            onProgress = onProgress
          )
          // Remember the mirror base that succeeded so subsequent downloads use it immediately
          extractBaseUrl(attemptUrl)?.let { preferredMirrorBase.set(it) }
          return info
        } catch (cancelled: DownloadCancelledException) {
          tmpFile.delete()
          throw cancelled
        } catch (t: Throwable) {
          tmpFile.delete()
          Log.w(TAG, "Mirror failed for $cleanName ($attemptUrl): ${t.javaClass.simpleName}: ${t.message}")
          errors.add(t)
        }
      }

      // Details are in the log above; this text is shown to the user as is.
      throw IllegalStateException(userMessageFor(errors), errors.lastOrNull())
    } finally {
      activeCancels.remove(cleanName, cancelFlag)
    }
  }

  private fun downloadSingleUrl(
    cleanName: String,
    urlString: String,
    expectedCompressedBytes: Long,
    expectedSha256: String,
    tmpFile: File,
    targetFile: File,
    cancelFlag: AtomicBoolean,
    onProgress: (downloadedBytes: Long, totalBytes: Long, progress: Double) -> Unit
  ): InstalledModelInfo {
    val connection = openFollowingRedirects(urlString)
    try {
      val code = connection.responseCode
      if (code !in 200..299) {
        throw IllegalStateException("HTTP $code downloading $cleanName")
      }
      val contentLength = connection.contentLengthLong.takeIf { it > 0L }
        ?: expectedCompressedBytes.takeIf { it > 0L }
        ?: -1L

      val countingStream = CountingInputStream(
        BufferedInputStream(connection.inputStream, 32 * 1024),
        cancelFlag
      ) { bytesRead ->
        val progress = if (contentLength > 0L) {
          (bytesRead.toDouble() / contentLength.toDouble()).coerceIn(0.0, 0.99)
        } else {
          0.0
        }
        onProgress(bytesRead, contentLength, progress)
      }

      val decodedStream: InputStream = openMaybeGzip(countingStream)

      val digest = MessageDigest.getInstance("SHA-256")
      decodedStream.use { input ->
        FileOutputStream(tmpFile).use { file ->
          val out = DigestOutputStream(file, digest)
          val buf = ByteArray(64 * 1024)
          while (true) {
            if (cancelFlag.get()) {
              throw DownloadCancelledException("Download cancelled for $cleanName")
            }
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
          }
          out.flush()
          file.fd.sync()
        }
      }

      val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
      if (sha256 != expectedSha256) {
        throw IllegalStateException("Downloaded file $cleanName is damaged or not the expected version")
      }

      if (!tmpFile.renameTo(targetFile)) {
        throw IllegalStateException("Failed to finalize model file $cleanName")
      }

      checksums.edit().putString(cleanName, sha256).apply()
      val finalSize = targetFile.length()
      onProgress(contentLength.coerceAtLeast(finalSize), contentLength.coerceAtLeast(finalSize), 1.0)
      return InstalledModelInfo(cleanName, finalSize, targetFile.absolutePath)
    } finally {
      connection.disconnect()
    }
  }

  fun cancelDownload(fileName: String): Boolean {
    val cleanName = sanitizeFileName(fileName)
    val flag = activeCancels[cleanName] ?: return false
    flag.set(true)
    return true
  }

  fun deleteModel(fileName: String): Boolean {
    val cleanName = sanitizeFileName(fileName)
    cancelDownload(cleanName)
    val file = getModelFile(cleanName)
    val tmp = File(getModelsDir(), "$cleanName.tmp")
    tmp.delete()
    checksums.edit().remove(cleanName).apply()
    return if (file.exists()) file.delete() else false
  }

  private fun openFollowingRedirects(initialUrl: String, rangeStart: Long = 0L): HttpURLConnection {
    var currentUrl = initialUrl
    var redirects = 0
    while (redirects < 6) {
      val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 10_000
        readTimeout = 45_000
        setRequestProperty("User-Agent", "TinyDictate-Android")
        setRequestProperty("Accept-Encoding", "identity")
        if (rangeStart > 0L) {
          setRequestProperty("Range", "bytes=$rangeStart-")
        }
      }
      val code = conn.responseCode
      if (code in 300..399) {
        val location = conn.getHeaderField("Location")
          ?: throw IllegalStateException("Redirect $code without Location header")
        conn.disconnect()
        currentUrl = URL(URL(currentUrl), location).toString()
        redirects++
        continue
      }
      return conn
    }
    throw IllegalStateException("Too many redirects downloading $initialUrl")
  }

  private fun userMessageFor(errors: List<Throwable>): String {
    val causes = errors.flatMap { error -> generateSequence(error) { it.cause }.toList() }
    val outOfSpace = causes.any { it.message?.contains("ENOSPC") == true }
    return if (outOfSpace) {
      "There isn’t enough free storage. Free up some space and try again."
    } else {
      "The download didn’t finish. Check your internet connection and try again."
    }
  }

  private fun sanitizeFileName(raw: String): String {
    val base = File(raw).name
    require(base.isNotEmpty() && !base.contains("..")) { "Invalid model filename: $raw" }
    return base
  }

  class DownloadCancelledException(message: String) : RuntimeException(message)

  private class CountingInputStream(
    private val delegate: InputStream,
    private val cancelFlag: AtomicBoolean,
    private val onProgress: (Long) -> Unit
  ) : InputStream() {
    private var totalRead = 0L
    private var lastReportedAt = 0L

    override fun read(): Int {
      if (cancelFlag.get()) throw DownloadCancelledException("Cancelled")
      val b = delegate.read()
      if (b >= 0) {
        totalRead++
        maybeReport()
      }
      return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (cancelFlag.get()) throw DownloadCancelledException("Cancelled")
      val n = delegate.read(b, off, len)
      if (n > 0) {
        totalRead += n
        maybeReport()
      }
      return n
    }

    private fun maybeReport() {
      // Time-based, so a fast connection does not flood the UI with updates.
      val now = System.nanoTime()
      if (now - lastReportedAt >= 200_000_000L) {
        lastReportedAt = now
        onProgress(totalRead)
      }
    }

    override fun close() = delegate.close()
  }

  companion object {
    private const val TAG = "ModelManager"
    const val VAD_FILE = "silero_vad.onnx"
    const val PARA_FILE = "tinypar.tpar"
    const val LID_FILE = "tinylid.bin"

    const val GITHUB_RAW_BASE_URL =
      "https://raw.githubusercontent.com/dkaraush/tinyasr/${ModelFiles.GITHUB_COMMIT}/models/"
    const val HF_BASE_URL =
      "https://huggingface.co/TelegramMessenger/TinyASR/resolve/${ModelFiles.HUGGING_FACE_COMMIT}/models/"
    const val JSDELIVR_BASE_URL =
      "https://cdn.jsdelivr.net/gh/dkaraush/tinyasr@${ModelFiles.GITHUB_COMMIT}/models/"
    private const val JSDELIVR_MAX_BYTES = 18_000_000L

    fun buildMirrorUrls(
      fileName: String,
      expectedCompressedBytes: Long = 0L,
      stickyBaseUrl: String? = null
    ): List<String> {
      val gzName = if (fileName.endsWith(".gz")) fileName else "$fileName.gz"
      val ordered = LinkedHashSet<String>()

      // 1. Prefer the mirror that already worked in this session
      if (!stickyBaseUrl.isNullOrBlank()) {
        if (stickyBaseUrl != JSDELIVR_BASE_URL || (expectedCompressedBytes in 1..JSDELIVR_MAX_BYTES)) {
          ordered.add(stickyBaseUrl + gzName)
        }
      }

      // 2. Primary: GitHub Raw (direct 200 OK on Fastly CDN, zero redirects)
      ordered.add(GITHUB_RAW_BASE_URL + gzName)

      // 3. Official Telegram Hugging Face mirror
      ordered.add(HF_BASE_URL + gzName)

      // 4. jsDelivr global CDN fallback for core models under 18 MB (VAD, TinyPar, TinyLID)
      if (expectedCompressedBytes in 1..JSDELIVR_MAX_BYTES ||
        gzName == "$VAD_FILE.gz" ||
        gzName == "$PARA_FILE.gz" ||
        gzName == "$LID_FILE.gz"
      ) {
        ordered.add(JSDELIVR_BASE_URL + gzName)
      }

      return ordered.toList()
    }

    private fun extractBaseUrl(url: String): String? = when {
      url.startsWith(GITHUB_RAW_BASE_URL) -> GITHUB_RAW_BASE_URL
      url.startsWith(HF_BASE_URL) -> HF_BASE_URL
      url.startsWith(JSDELIVR_BASE_URL) -> JSDELIVR_BASE_URL
      else -> null
    }

    fun openMaybeGzip(input: InputStream): InputStream {
      val pb = PushbackInputStream(input, 2)
      val b1 = pb.read()
      val b2 = pb.read()
      if (b2 >= 0) pb.unread(b2)
      if (b1 >= 0) pb.unread(b1)
      return if (b1 == 0x1f && b2 == 0x8b) {
        GZIPInputStream(pb, 32 * 1024)
      } else {
        pb
      }
    }
  }
}
