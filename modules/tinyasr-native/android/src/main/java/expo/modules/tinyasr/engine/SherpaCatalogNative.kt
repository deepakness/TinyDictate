package expo.modules.tinyasr.engine

/**
 * Curated Sherpa-ONNX models available alongside TinyASR.
 *
 * Every model here uses direct, verified Hugging Face file URLs (INT8/quantized ONNX/ORT) so the
 * app never needs `.tar.bz2` archive extraction or 2x temporary disk space.
 *
 * Must stay in sync with `src/data/extraModels.ts` (enforced by `tests/languages.test.ts`).
 */
enum class SherpaModelKind {
  PARAKEET_TDT,
  SENSE_VOICE,
  MOONSHINE_V2,
  CANARY,
  GIGA_AM_TRANSDUCER,
  WHISPER,
}

data class SherpaModelFileSpec(
  val remoteName: String,
  val localName: String,
  val bytes: Long
)

data class SherpaModelSpec(
  val id: String,
  val name: String,
  val kind: SherpaModelKind,
  val hfRepo: String,
  val languages: List<String>,
  val builtInAutoDetect: Boolean,
  val recommendedMinRamGb: Int,
  val files: List<SherpaModelFileSpec>,
  val encoderFile: String = "",
  val decoderFile: String = "",
  val joinerFile: String = "",
  val singleModelFile: String = "",
  val tokensFile: String = "tokens.txt",
  val featureDim: Int = 80
) {
  val totalBytes: Long
    get() = files.sumOf { it.bytes }

  /** Models fast enough to emit periodic simulated-streaming partials while speech is active. */
  val supportsLivePartials: Boolean
    get() = kind == SherpaModelKind.MOONSHINE_V2 ||
      kind == SherpaModelKind.SENSE_VOICE ||
      kind == SherpaModelKind.CANARY

  fun fileUrl(remoteName: String): String =
    "https://huggingface.co/$hfRepo/resolve/main/$remoteName"
}

object SherpaCatalogNative {
  /** Official 99 languages supported by Whisper Base / Small (v1/v2). */
  val WHISPER_V2_LANGUAGES: Set<String> = setOf(
    "en", "zh", "de", "es", "ru", "ko", "fr", "ja", "pt", "tr", "pl", "ca", "nl", "ar", "sv",
    "it", "id", "hi", "fi", "vi", "he", "uk", "el", "ms", "cs", "ro", "da", "hu", "ta", "no",
    "th", "ur", "hr", "bg", "lt", "la", "mi", "ml", "cy", "sk", "te", "fa", "lv", "bn", "sr",
    "az", "sl", "kn", "et", "mk", "br", "eu", "is", "hy", "ne", "mn", "bs", "kk", "sq", "sw",
    "gl", "mr", "pa", "si", "km", "sn", "yo", "so", "af", "oc", "ka", "be", "tg", "sd", "gu",
    "am", "yi", "lo", "uz", "fo", "ht", "ps", "tk", "nn", "mt", "sa", "lb", "my", "bo", "tl",
    "mg", "as", "tt", "haw", "ln", "ha", "ba", "jw", "su"
  )

  /** Whisper Large-v3 / Turbo adds Cantonese ("yue") to the v2 language table. */
  val WHISPER_V3_LANGUAGES: Set<String> = WHISPER_V2_LANGUAGES + "yue"

  fun whisperSupportedLanguages(modelId: String): Set<String> =
    if (modelId == "whisper-turbo") WHISPER_V3_LANGUAGES else WHISPER_V2_LANGUAGES

  val MODELS: List<SherpaModelSpec> = listOf(
    SherpaModelSpec(
      id = "moonshine-tiny-en",
      name = "Moonshine v2 Tiny (English)",
      kind = SherpaModelKind.MOONSHINE_V2,
      hfRepo = "csukuangfj2/sherpa-onnx-moonshine-tiny-en-quantized-2026-02-27",
      languages = listOf("en"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 3,
      files = listOf(
        SherpaModelFileSpec("encoder_model.ort", "encoder_model.ort", 13_281_600L),
        SherpaModelFileSpec("decoder_model_merged.ort", "decoder_model_merged.ort", 30_412_256L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 549_350L),
      ),
      encoderFile = "encoder_model.ort",
      decoderFile = "decoder_model_merged.ort",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "moonshine-base-en",
      name = "Moonshine v2 Base (English)",
      kind = SherpaModelKind.MOONSHINE_V2,
      hfRepo = "csukuangfj2/sherpa-onnx-moonshine-base-en-quantized-2026-02-27",
      languages = listOf("en"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("encoder_model.ort", "encoder_model.ort", 31_326_816L),
        SherpaModelFileSpec("decoder_model_merged.ort", "decoder_model_merged.ort", 109_424_400L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 549_350L),
      ),
      encoderFile = "encoder_model.ort",
      decoderFile = "decoder_model_merged.ort",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "moonshine-base-es",
      name = "Moonshine v2 Base (Spanish)",
      kind = SherpaModelKind.MOONSHINE_V2,
      hfRepo = "csukuangfj2/sherpa-onnx-moonshine-base-es-quantized-2026-02-27",
      languages = listOf("es"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("encoder_model.ort", "encoder_model.ort", 20_964_320L),
        SherpaModelFileSpec("decoder_model_merged.ort", "decoder_model_merged.ort", 43_612_200L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 532_090L),
      ),
      encoderFile = "encoder_model.ort",
      decoderFile = "decoder_model_merged.ort",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "moonshine-base-ar",
      name = "Moonshine v2 Base (Arabic)",
      kind = SherpaModelKind.MOONSHINE_V2,
      hfRepo = "csukuangfj2/sherpa-onnx-moonshine-base-ar-quantized-2026-02-27",
      languages = listOf("ar"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("encoder_model.ort", "encoder_model.ort", 31_326_824L),
        SherpaModelFileSpec("decoder_model_merged.ort", "decoder_model_merged.ort", 109_424_552L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 549_350L),
      ),
      encoderFile = "encoder_model.ort",
      decoderFile = "decoder_model_merged.ort",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "sensevoice-small",
      name = "SenseVoice Small (CJK + EN)",
      kind = SherpaModelKind.SENSE_VOICE,
      hfRepo = "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09",
      languages = listOf("zh-Hans", "zh-Hant", "yue", "en", "ja", "ko"),
      builtInAutoDetect = true,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("model.int8.onnx", "model.int8.onnx", 237_115_547L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 315_894L),
      ),
      singleModelFile = "model.int8.onnx",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "canary-180m-flash",
      name = "NVIDIA Canary 180M Flash",
      kind = SherpaModelKind.CANARY,
      hfRepo = "csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8",
      languages = listOf("en", "es", "de", "fr"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("encoder.int8.onnx", "encoder.int8.onnx", 132_678_643L),
        SherpaModelFileSpec("decoder.int8.onnx", "decoder.int8.onnx", 74_437_848L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 53_555L),
      ),
      encoderFile = "encoder.int8.onnx",
      decoderFile = "decoder.int8.onnx",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "gigaam-v3-ru",
      name = "GigaAM v3 Punct (Russian)",
      kind = SherpaModelKind.GIGA_AM_TRANSDUCER,
      hfRepo = "csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v3-russian-2025-12-16",
      languages = listOf("ru"),
      builtInAutoDetect = false,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("encoder.int8.onnx", "encoder.int8.onnx", 224_570_820L),
        SherpaModelFileSpec("decoder.onnx", "decoder.onnx", 4_600_132L),
        SherpaModelFileSpec("joiner.onnx", "joiner.onnx", 2_712_896L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 13_354L),
      ),
      encoderFile = "encoder.int8.onnx",
      decoderFile = "decoder.onnx",
      joinerFile = "joiner.onnx",
      tokensFile = "tokens.txt",
      featureDim = 64,
    ),
    SherpaModelSpec(
      id = "parakeet-tdt-v3",
      name = "NVIDIA Parakeet TDT 0.6B v3",
      kind = SherpaModelKind.PARAKEET_TDT,
      hfRepo = "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
      languages = listOf(
        "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it",
        "lv", "lt", "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk"
      ),
      builtInAutoDetect = true,
      recommendedMinRamGb = 8,
      files = listOf(
        SherpaModelFileSpec("encoder.int8.onnx", "encoder.int8.onnx", 653_312_901L),
        SherpaModelFileSpec("decoder.int8.onnx", "decoder.int8.onnx", 11_845_274L),
        SherpaModelFileSpec("joiner.int8.onnx", "joiner.int8.onnx", 6_355_277L),
        SherpaModelFileSpec("tokens.txt", "tokens.txt", 93_939L),
      ),
      encoderFile = "encoder.int8.onnx",
      decoderFile = "decoder.int8.onnx",
      joinerFile = "joiner.int8.onnx",
      tokensFile = "tokens.txt",
    ),
    SherpaModelSpec(
      id = "whisper-base",
      name = "Whisper Base (Multilingual)",
      kind = SherpaModelKind.WHISPER,
      hfRepo = "csukuangfj/sherpa-onnx-whisper-base",
      languages = listOf("*"),
      builtInAutoDetect = true,
      recommendedMinRamGb = 4,
      files = listOf(
        SherpaModelFileSpec("base-encoder.int8.onnx", "base-encoder.int8.onnx", 29_120_534L),
        SherpaModelFileSpec("base-decoder.int8.onnx", "base-decoder.int8.onnx", 130_672_026L),
        SherpaModelFileSpec("base-tokens.txt", "base-tokens.txt", 816_730L),
      ),
      encoderFile = "base-encoder.int8.onnx",
      decoderFile = "base-decoder.int8.onnx",
      tokensFile = "base-tokens.txt",
    ),
    SherpaModelSpec(
      id = "whisper-small",
      name = "Whisper Small (Multilingual)",
      kind = SherpaModelKind.WHISPER,
      hfRepo = "csukuangfj/sherpa-onnx-whisper-small",
      languages = listOf("*"),
      builtInAutoDetect = true,
      recommendedMinRamGb = 6,
      files = listOf(
        SherpaModelFileSpec("small-encoder.int8.onnx", "small-encoder.int8.onnx", 112_442_483L),
        SherpaModelFileSpec("small-decoder.int8.onnx", "small-decoder.int8.onnx", 262_226_114L),
        SherpaModelFileSpec("small-tokens.txt", "small-tokens.txt", 816_730L),
      ),
      encoderFile = "small-encoder.int8.onnx",
      decoderFile = "small-decoder.int8.onnx",
      tokensFile = "small-tokens.txt",
    ),
    SherpaModelSpec(
      id = "whisper-turbo",
      name = "Whisper Large-v3-Turbo",
      kind = SherpaModelKind.WHISPER,
      hfRepo = "csukuangfj/sherpa-onnx-whisper-turbo",
      languages = listOf("*"),
      builtInAutoDetect = true,
      recommendedMinRamGb = 8,
      files = listOf(
        SherpaModelFileSpec("turbo-encoder.int8.onnx", "turbo-encoder.int8.onnx", 674_716_297L),
        SherpaModelFileSpec("turbo-decoder.int8.onnx", "turbo-decoder.int8.onnx", 361_080_764L),
        SherpaModelFileSpec("turbo-tokens.txt", "turbo-tokens.txt", 816_730L),
      ),
      encoderFile = "turbo-encoder.int8.onnx",
      decoderFile = "turbo-decoder.int8.onnx",
      tokensFile = "turbo-tokens.txt",
    ),
  )

  private val BY_ID = MODELS.associateBy { it.id }

  fun find(id: String?): SherpaModelSpec? = if (id.isNullOrBlank()) null else BY_ID[id]

  fun supportsLanguage(spec: SherpaModelSpec, langCode: String): Boolean {
    if (langCode.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) return true
    val base = langCode.trim().lowercase().substringBefore('-').substringBefore('_')
    if (spec.kind == SherpaModelKind.WHISPER) {
      return whisperSupportedLanguages(spec.id).contains(base)
    }
    if (spec.languages.contains("*")) return true
    return spec.languages.any {
      it.equals(langCode, ignoreCase = true) ||
        it.equals(base, ignoreCase = true) ||
        it.startsWith("$base-", ignoreCase = true)
    }
  }

  /**
   * Checks whether [spec] can serve [requestedLang] given the user's preferred language codes.
   * - Explicit language: must be directly supported by [spec].
   * - `"auto"`: the model must support every preferred language, or it would write the others as
   *   nonsense. With several languages it must also detect them itself. Otherwise TinyASR is used.
   *   Must match `modelUsedForAuto` in `extraModels.ts`.
   */
  fun supportsRequest(
    spec: SherpaModelSpec,
    requestedLang: String,
    preferredCodes: List<String>
  ): Boolean {
    val trimmed = requestedLang.trim()
    if (!trimmed.equals(DictationSettings.LANG_AUTO, ignoreCase = true) && trimmed.isNotEmpty()) {
      return supportsLanguage(spec, trimmed)
    }
    if (preferredCodes.isEmpty()) return true
    if (preferredCodes.distinct().size > 1 && !spec.builtInAutoDetect) return false
    return preferredCodes.all { supportsLanguage(spec, it) }
  }
}
