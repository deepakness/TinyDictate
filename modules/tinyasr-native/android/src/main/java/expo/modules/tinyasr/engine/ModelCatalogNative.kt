package expo.modules.tinyasr.engine

data class LanguageChoice(
  val packFile: String,
  val code: String,
  val label: String
)

/**
 * Lightweight native catalog mapping official TinyASR pack filenames to their language codes,
 * so the Voice IME and RecognitionService can switch languages without needing JS running.
 */
object ModelCatalogNative {
  private val packLanguages: Map<String, List<Pair<String, String>>> = linkedMapOf(
    "en.tzf" to listOf("en" to "English"),
    "en-ru-uk.tzf" to listOf("en" to "English", "ru" to "Russian", "uk" to "Ukrainian"),
    "hi-mr-ur.tzf" to listOf("hi" to "Hindi", "mr" to "Marathi", "ur" to "Urdu"),
    "en-es-it-pt.tzf" to listOf("es" to "Spanish", "it" to "Italian", "pt" to "Portuguese"),
    "fr-de.tzf" to listOf("fr" to "French", "de" to "German"),
    "zh.tzf" to listOf("zh-Hans" to "Chinese (Simplified)", "zh-Hant" to "Chinese (Traditional)"),
    "ar.tzf" to listOf("ar" to "Arabic (MSA)", "ar-EG" to "Arabic (Egypt)", "ar-Levantine" to "Arabic (Levantine)", "ar-Gulf" to "Arabic (Gulf)", "ar-MA" to "Arabic (Morocco)"),
    "ja.tzf" to listOf("ja" to "Japanese", "ja-Hira" to "Japanese (Hiragana)", "ja-Kana" to "Japanese (Katakana)"),
    "ko.tzf" to listOf("ko" to "Korean"),
    "ta-te-kn-ml.tzf" to listOf("ta" to "Tamil", "te" to "Telugu", "kn" to "Kannada", "ml" to "Malayalam"),
    "gu-bn-pa-si-or-as.tzf" to listOf("gu" to "Gujarati", "bn" to "Bengali", "pa" to "Punjabi", "si" to "Sinhala", "or" to "Odia", "as" to "Assamese"),
    "bn.tzf" to listOf("bn" to "Bengali (dedicated)"),
    "id-ms.tzf" to listOf("id" to "Indonesian", "ms" to "Malay"),
    "tr-az.tzf" to listOf("tr" to "Turkish", "az" to "Azerbaijani"),
    "pl-cs-sk.tzf" to listOf("pl" to "Polish", "cs" to "Czech", "sk" to "Slovak"),
    "nl-sv-no-da-is-af.tzf" to listOf("nl" to "Dutch", "sv" to "Swedish", "no-Bokmål" to "Norwegian (Bokmål)", "no-Nynorsk" to "Norwegian (Nynorsk)", "da" to "Danish", "is" to "Icelandic", "af" to "Afrikaans"),
    "bg-sr-hr-bs-sl-mk.tzf" to listOf("bg" to "Bulgarian", "sr" to "Serbian (Cyrillic)", "sr_latn" to "Serbian (Latin)", "hr" to "Croatian", "bs" to "Bosnian", "sl" to "Slovenian", "mk" to "Macedonian"),
    "vi.tzf" to listOf("vi" to "Vietnamese"),
    "th-lo.tzf" to listOf("th" to "Thai", "lo" to "Lao"),
    "fa.tzf" to listOf("fa" to "Persian"),
    "en-fa.tzf" to listOf("fa" to "Persian", "en" to "English"),
    "he.tzf" to listOf("he" to "Hebrew"),
    "el.tzf" to listOf("el" to "Greek"),
    "hu-fi-et.tzf" to listOf("hu" to "Hungarian", "fi" to "Finnish", "et" to "Estonian"),
    "ro-sq.tzf" to listOf("ro" to "Romanian", "sq" to "Albanian"),
    "uz.tzf" to listOf("uz-Latn" to "Uzbek (Latin)", "uz-Cyrl" to "Uzbek (Cyrillic)", "uz-Latin-Russian" to "Uzbek (Mixed)"),
    "kk-ky.tzf" to listOf("kk" to "Kazakh", "ky" to "Kyrgyz"),
    "ka-hy.tzf" to listOf("ka" to "Georgian", "hy" to "Armenian"),
    "lt-lv.tzf" to listOf("lt" to "Lithuanian", "lv" to "Latvian"),
    "yue.tzf" to listOf("yue" to "Cantonese"),
    "my.tzf" to listOf("my" to "Burmese"),
    "en-km.tzf" to listOf("km" to "Khmer"),
    "ku.tzf" to listOf("ku-Kurmanji" to "Kurdish (Kurmanji)", "ku-Sorani" to "Kurdish (Sorani)"),
    "tt-ba.tzf" to listOf("tt" to "Tatar", "ba" to "Bashkir"),
    "mn.tzf" to listOf("mn" to "Mongolian"),
    "tg.tzf" to listOf("tg" to "Tajik"),
    "tk.tzf" to listOf("tk" to "Turkmen"),
    "am.tzf" to listOf("am" to "Amharic"),
    "be.tzf" to listOf("be" to "Belarusian")
  )

  fun labelFor(code: String): String =
    packLanguages.values.flatten().firstOrNull { it.first.equals(code, ignoreCase = true) }?.second
      ?: code.uppercase()

  fun getLanguageChoicesForPacks(installedPackFiles: List<String>): List<LanguageChoice> {
    val result = mutableListOf<LanguageChoice>()
    for (pack in installedPackFiles) {
      val langs = packLanguages[pack]
      if (langs != null) {
        for ((code, label) in langs) {
          result.add(LanguageChoice(pack, code, label))
        }
      } else if (pack.endsWith(".tzf")) {
        val code = pack.removeSuffix(".tzf").substringBefore('-')
        result.add(LanguageChoice(pack, code, code.uppercase()))
      }
    }
    return result
  }

  /**
   * The code to use for [requested] in a model that has [modelLanguages], or null when the model is empty.
   * Keeps to the codes above: the model may only know variants ("en-US"), and takes "en" for the first of them.
   */
  fun resolveModelLanguage(packFile: String, modelLanguages: List<String>, requested: String): String? {
    fun matches(language: String, code: String) =
      language.equals(code, ignoreCase = true) ||
        language.startsWith("$code-", ignoreCase = true) ||
        language.startsWith("${code}_", ignoreCase = true)

    val base = requested.substringBefore('-').substringBefore('_')
    val model = modelLanguages.firstOrNull { it.equals(requested, ignoreCase = true) }
      ?: modelLanguages.firstOrNull { matches(it, base) }
      ?: modelLanguages.firstOrNull()
      ?: return null
    val known = packLanguages[packFile].orEmpty().map { it.first }
    return known.firstOrNull { it.equals(model, ignoreCase = true) }
      ?: known.firstOrNull { matches(model, it) }
      ?: model
  }

  fun findBestInstalledMatch(requestedTag: String, installedPackFiles: List<String>): LanguageChoice? {
    val choices = getLanguageChoicesForPacks(installedPackFiles)
    if (choices.isEmpty()) return null
    val normalized = requestedTag.replace('_', '-').trim()
    val exact = choices.firstOrNull { it.code.equals(normalized, ignoreCase = true) }
    if (exact != null) return exact
    val base = normalized.substringBefore('-')
    return choices.firstOrNull {
      it.code.equals(base, ignoreCase = true) ||
        it.code.startsWith("$base-", ignoreCase = true)
    }
  }

  /**
   * Builds the ordered candidate languages for TinyLID auto-detection.
   *
   * - Respects `preferredKeys` (`"<packFile>:<langCode>"`) for installed packs so shared packs
   *   (e.g. `hi-mr-ur.tzf` when the user only wants Hindi) do not accidentally detect Urdu.
   * - For any installed pack with no explicit entries in `preferredKeys`, includes ONLY that
   *   pack's primary (first) language (e.g. `en` for `en-ru-uk.tzf`, `hi` for `hi-mr-ur.tzf`),
   *   avoiding sister-language script conflicts like Hindi vs Urdu unless explicitly opted in.
   *   A language that is already there from another pack is not added again.
   */
  fun resolveAutoCandidates(
    installedPackFiles: List<String>,
    preferredKeys: List<String>
  ): List<LanguageChoice> {
    val installedPacks = installedPackFiles.filter { it.endsWith(".tzf") }.distinct()
      .sortedBy { pack -> packLanguages.keys.indexOf(pack).takeIf { it >= 0 } ?: Int.MAX_VALUE }
    val installedSet = installedPacks.toSet()
    if (installedSet.isEmpty()) return emptyList()

    val allInstalledChoices = getLanguageChoicesForPacks(installedPacks)
    val result = mutableListOf<LanguageChoice>()
    val seenKeys = mutableSetOf<String>()
    val coveredPacks = mutableSetOf<String>()

    for (rawKey in preferredKeys) {
      val sep = rawKey.indexOf(':')
      if (sep <= 0) continue
      val pack = rawKey.substring(0, sep).trim()
      val code = rawKey.substring(sep + 1).trim()
      if (!installedSet.contains(pack)) continue
      val match = allInstalledChoices.firstOrNull {
        it.packFile == pack && it.code.equals(code, ignoreCase = true)
      } ?: LanguageChoice(pack, code, code.uppercase())
      val dedupKey = "${match.packFile}:${match.code.lowercase()}"
      if (seenKeys.add(dedupKey)) {
        result.add(match)
        coveredPacks.add(pack)
      }
    }

    for (pack in installedPacks) {
      if (coveredPacks.contains(pack)) continue
      val primary = allInstalledChoices.firstOrNull { it.packFile == pack } ?: continue
      if (result.any { it.code.equals(primary.code, ignoreCase = true) }) continue
      val dedupKey = "${primary.packFile}:${primary.code.lowercase()}"
      if (seenKeys.add(dedupKey)) {
        result.add(primary)
      }
    }

    return result
  }
}
