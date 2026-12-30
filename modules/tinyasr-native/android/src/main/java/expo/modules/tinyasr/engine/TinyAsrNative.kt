package expo.modules.tinyasr.engine

object TinyAsrNative {
  @Volatile
  private var loaded = false

  @Volatile
  private var loadError: Throwable? = null

  fun ensureLoaded() {
    if (loaded) return
    synchronized(this) {
      if (loaded) return
      try {
        System.loadLibrary("tinyasr_jni")
        loaded = true
      } catch (t: Throwable) {
        loadError = t
        throw t
      }
    }
  }

  fun isLoaded(): Boolean = loaded
  fun getLoadError(): String? = loadError?.message

  @JvmStatic external fun nativeVersion(): Int
  @JvmStatic external fun nativePinToBigCores(): Int
  @JvmStatic external fun nativeLoadFile(asrPath: String, vadPath: String): Long
  @JvmStatic external fun nativeSetParaFile(modelPtr: Long, paraPath: String?): Boolean
  @JvmStatic external fun nativeSetThreads(modelPtr: Long, threads: Int)
  @JvmStatic external fun nativeChunkMs(modelPtr: Long): Int
  @JvmStatic external fun nativeGetLanguages(modelPtr: Long): Array<String>
  @JvmStatic external fun nativeFreeModel(modelPtr: Long)

  @JvmStatic external fun nativeSessionNew(
    modelPtr: Long,
    lang: String,
    beam: Int,
    lowCpu: Boolean
  ): Long

  @JvmStatic external fun nativeSessionPush(
    sessionPtr: Long,
    pcm: FloatArray,
    length: Int
  ): String

  @JvmStatic external fun nativeSessionFinish(sessionPtr: Long): String
  @JvmStatic external fun nativeSessionFree(sessionPtr: Long)

  @JvmStatic external fun nativeTranscribePcm(
    modelPtr: Long,
    lang: String,
    pcm: FloatArray,
    beam: Int
  ): String

  @JvmStatic external fun nativeLidLoadFile(lidPath: String, vadPath: String?): Long
  @JvmStatic external fun nativeLidSetThreads(lidPtr: Long, threads: Int)
  @JvmStatic external fun nativeLidDetect(
    lidPtr: Long,
    pcm: FloatArray,
    length: Int,
    candidatesCsv: String?
  ): String?
  @JvmStatic external fun nativeLidFree(lidPtr: Long)
}
