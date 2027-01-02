package expo.modules.tinyasr.engine

import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCanaryModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * On-device Sherpa-ONNX backend supporting Parakeet TDT v3, SenseVoice-Small, Moonshine v2,
 * Canary 180M Flash, GigaAM v3, and Whisper (Base / Small / Large-v3-Turbo).
 *
 * Strictly accessed on `TinyAsrEngine`'s dedicated engine thread.
 */
class SherpaOnnxBackend(private val modelManager: ModelManager) {
  data class DecodeOutput(
    val text: String,
    val detectedLanguage: String?
  )

  private var loadedModelId: String? = null
  private var loadedLanguageHint: String? = null
  private var recognizer: OfflineRecognizer? = null
  private var vad: Vad? = null

  fun loadedId(): String? = loadedModelId

  fun ensureLoaded(spec: SherpaModelSpec, languageHint: String, threads: Int) {
    val normalizedHint = normalizeHint(spec, languageHint)
    if (recognizer != null && loadedModelId == spec.id && loadedLanguageHint == normalizedHint) {
      return
    }
    unloadRecognizerOnly()

    val dir = modelManager.getSherpaModelDir(spec.id)
    if (!modelManager.hasSherpaModel(spec.id)) {
      throw IllegalStateException("${spec.name} is not downloaded yet. Open Languages & Models to download it.")
    }

    val modelConfig = buildModelConfig(spec, dir, normalizedHint, threads.coerceIn(1, 4))
    val recognizerConfig = OfflineRecognizerConfig(
      featConfig = FeatureConfig(sampleRate = 16_000, featureDim = spec.featureDim),
      modelConfig = modelConfig,
      decodingMethod = "greedy_search"
    )
    recognizer = OfflineRecognizer(assetManager = null, config = recognizerConfig)
    loadedModelId = spec.id
    loadedLanguageHint = normalizedHint
    Log.i(TAG, "Loaded Sherpa-ONNX model ${spec.id} (kind=${spec.kind}, lang='$normalizedHint', threads=$threads)")
  }

  fun ensureVad(maxSpeechDurationSec: Float = 15.0f, minSilenceDurationSec: Float = 0.55f): Vad {
    vad?.let { return it }
    val vadFile = modelManager.getVadFile()
    if (!vadFile.exists() || vadFile.length() < 100_000L) {
      throw IllegalStateException("Silero VAD model (${ModelManager.VAD_FILE}) is missing. Open TinyDictate to download it.")
    }
    val config = VadModelConfig(
      sileroVadModelConfig = SileroVadModelConfig(
        model = vadFile.absolutePath,
        threshold = 0.5f,
        minSilenceDuration = minSilenceDurationSec,
        minSpeechDuration = 0.25f,
        windowSize = VAD_WINDOW_SIZE,
        maxSpeechDuration = maxSpeechDurationSec
      ),
      sampleRate = 16_000,
      numThreads = 1,
      provider = "cpu"
    )
    return Vad(assetManager = null, config = config).also { vad = it }
  }

  fun decodeSegment(samples: FloatArray, customWords: String? = null): DecodeOutput {
    val rec = recognizer ?: throw IllegalStateException("Sherpa-ONNX recognizer is not loaded")
    if (samples.isEmpty()) return DecodeOutput("", null)
    val stream = rec.createStream()
    try {
      stream.acceptWaveform(samples, 16_000)
      rec.decode(stream)
      val result = rec.getResult(stream)
      val cleaned = cleanTranscript(result.text)
      val finalText = if (!customWords.isNullOrBlank()) {
        CustomWordCorrector.apply(cleaned, customWords)
      } else {
        cleaned
      }
      val lang = cleanLangTag(result.lang)
      return DecodeOutput(finalText, lang)
    } finally {
      stream.release()
    }
  }

  fun unloadRecognizerOnly() {
    recognizer?.let {
      try {
        it.release()
      } catch (t: Throwable) {
        Log.e(TAG, "Error releasing Sherpa-ONNX recognizer", t)
      }
    }
    recognizer = null
    loadedModelId = null
    loadedLanguageHint = null
  }

  fun unloadAll() {
    unloadRecognizerOnly()
    vad?.let {
      try {
        it.release()
      } catch (t: Throwable) {
        Log.e(TAG, "Error releasing Sherpa-ONNX VAD", t)
      }
    }
    vad = null
  }

  private fun buildModelConfig(
    spec: SherpaModelSpec,
    dir: File,
    langHint: String,
    threads: Int
  ): OfflineModelConfig {
    val tokens = File(dir, spec.tokensFile).absolutePath
    return when (spec.kind) {
      SherpaModelKind.PARAKEET_TDT, SherpaModelKind.GIGA_AM_TRANSDUCER -> OfflineModelConfig(
        transducer = OfflineTransducerModelConfig(
          encoder = File(dir, spec.encoderFile).absolutePath,
          decoder = File(dir, spec.decoderFile).absolutePath,
          joiner = File(dir, spec.joinerFile).absolutePath
        ),
        tokens = tokens,
        numThreads = threads,
        provider = "cpu",
        modelType = "nemo_transducer"
      )

      SherpaModelKind.SENSE_VOICE -> OfflineModelConfig(
        senseVoice = OfflineSenseVoiceModelConfig(
          model = File(dir, spec.singleModelFile).absolutePath,
          language = langHint,
          useInverseTextNormalization = true
        ),
        tokens = tokens,
        numThreads = threads,
        provider = "cpu"
      )

      SherpaModelKind.MOONSHINE_V2 -> OfflineModelConfig(
        moonshine = OfflineMoonshineModelConfig(
          encoder = File(dir, spec.encoderFile).absolutePath,
          mergedDecoder = File(dir, spec.decoderFile).absolutePath
        ),
        tokens = tokens,
        numThreads = threads,
        provider = "cpu"
      )

      SherpaModelKind.CANARY -> OfflineModelConfig(
        canary = OfflineCanaryModelConfig(
          encoder = File(dir, spec.encoderFile).absolutePath,
          decoder = File(dir, spec.decoderFile).absolutePath,
          srcLang = langHint.ifBlank { "en" },
          tgtLang = langHint.ifBlank { "en" },
          usePnc = true
        ),
        tokens = tokens,
        numThreads = threads,
        provider = "cpu"
      )

      SherpaModelKind.WHISPER -> OfflineModelConfig(
        whisper = OfflineWhisperModelConfig(
          encoder = File(dir, spec.encoderFile).absolutePath,
          decoder = File(dir, spec.decoderFile).absolutePath,
          language = langHint,
          task = "transcribe"
        ),
        tokens = tokens,
        numThreads = threads,
        provider = "cpu",
        modelType = "whisper"
      )
    }
  }

  private fun normalizeHint(spec: SherpaModelSpec, raw: String): String {
    val trimmed = raw.trim().lowercase()
    val isAuto = trimmed.isEmpty() || trimmed == DictationSettings.LANG_AUTO
    val base = trimmed.substringBefore('-').substringBefore('_')
    return when (spec.kind) {
      SherpaModelKind.SENSE_VOICE -> if (isAuto) "" else when (base) {
        "zh", "en", "ja", "ko", "yue" -> base
        else -> ""
      }
      SherpaModelKind.WHISPER -> if (isAuto) {
        ""
      } else {
        // Sherpa-ONNX Whisper calls _Exit(-1) on unknown language tokens; never pass unsupported codes.
        if (SherpaCatalogNative.whisperSupportedLanguages(spec.id).contains(base)) base else ""
      }
      SherpaModelKind.CANARY -> when (base) {
        "en", "es", "de", "fr" -> base
        else -> "en"
      }
      else -> ""
    }
  }

  private fun cleanTranscript(raw: String): String =
    raw.replace(Regex("<\\|[^|]+\\|>"), "").replace(Regex("\\s+"), " ").trim()

  private fun cleanLangTag(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val cleaned = raw.replace("<|", "").replace("|>", "").trim()
    return cleaned.takeIf { it.isNotEmpty() }
  }

  companion object {
    private const val TAG = "SherpaOnnxBackend"
    const val VAD_WINDOW_SIZE = 512
  }
}
