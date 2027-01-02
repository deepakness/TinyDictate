package expo.modules.tinyasr.engine

import java.util.LinkedHashMap

/**
 * Infers a zero-cost, 100% local language prior from the Unicode script of text already in the
 * focused field (never stored or transmitted) and an in-memory per-app LRU of recent languages.
 */
object ScriptPrior {
  private enum class Script {
    LATIN,
    DEVANAGARI,
    CYRILLIC,
    ARABIC,
    HEBREW,
    GREEK,
    HANGUL,
    JAPANESE_KANA,
    HAN,
    TAMIL,
    TELUGU,
    KANNADA,
    MALAYALAM,
    GUJARATI,
    BENGALI,
    GURMUKHI,
    SINHALA,
    ODIA,
    THAI,
    LAO,
    MYANMAR,
    KHMER,
    GEORGIAN,
    ARMENIAN,
    ETHIOPIC,
  }

  private fun scriptOf(ch: Char): Script? {
    val c = ch.code
    return when {
      c in 0x0041..0x024F || c in 0x1E00..0x1EFF -> Script.LATIN
      c in 0x0900..0x097F -> Script.DEVANAGARI
      c in 0x0400..0x052F -> Script.CYRILLIC
      c in 0x0600..0x06FF || c in 0x0750..0x077F -> Script.ARABIC
      c in 0x0590..0x05FF -> Script.HEBREW
      c in 0x0370..0x03FF -> Script.GREEK
      c in 0xAC00..0xD7AF || c in 0x1100..0x11FF || c in 0x3130..0x318F -> Script.HANGUL
      c in 0x3040..0x30FF -> Script.JAPANESE_KANA
      c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF -> Script.HAN
      c in 0x0B80..0x0BFF -> Script.TAMIL
      c in 0x0C00..0x0C7F -> Script.TELUGU
      c in 0x0C80..0x0CFF -> Script.KANNADA
      c in 0x0D00..0x0D7F -> Script.MALAYALAM
      c in 0x0A80..0x0AFF -> Script.GUJARATI
      c in 0x0980..0x09FF -> Script.BENGALI
      c in 0x0A00..0x0A7F -> Script.GURMUKHI
      c in 0x0D80..0x0DFF -> Script.SINHALA
      c in 0x0B00..0x0B7F -> Script.ODIA
      c in 0x0E00..0x0E7F -> Script.THAI
      c in 0x0E80..0x0EFF -> Script.LAO
      c in 0x1000..0x109F -> Script.MYANMAR
      c in 0x1780..0x17FF -> Script.KHMER
      c in 0x10A0..0x10FF -> Script.GEORGIAN
      c in 0x0530..0x058F -> Script.ARMENIAN
      c in 0x1200..0x137F -> Script.ETHIOPIC
      else -> null
    }
  }

  private fun matchesScript(choice: LanguageChoice, script: Script): Boolean {
    val code = choice.code.lowercase()
    val base = code.substringBefore('-').substringBefore('_')
    return when (script) {
      Script.DEVANAGARI -> base in setOf("hi", "mr")
      Script.CYRILLIC -> code.contains("cyrl") ||
        (base in setOf("ru", "uk", "be", "bg", "mk", "kk", "ky", "tt", "ba", "mn", "tg", "sr") && !code.contains("latn"))
      Script.ARABIC -> base in setOf("ar", "ur", "fa") || code == "ku-sorani"
      Script.HEBREW -> base == "he"
      Script.GREEK -> base == "el"
      Script.HANGUL -> base == "ko"
      Script.JAPANESE_KANA -> base == "ja"
      Script.HAN -> base in setOf("zh", "yue", "ja")
      Script.TAMIL -> base == "ta"
      Script.TELUGU -> base == "te"
      Script.KANNADA -> base == "kn"
      Script.MALAYALAM -> base == "ml"
      Script.GUJARATI -> base == "gu"
      Script.BENGALI -> base in setOf("bn", "as")
      Script.GURMUKHI -> base == "pa"
      Script.SINHALA -> base == "si"
      Script.ODIA -> base == "or"
      Script.THAI -> base == "th"
      Script.LAO -> base == "lo"
      Script.MYANMAR -> base == "my"
      Script.KHMER -> base == "km"
      Script.GEORGIAN -> base == "ka"
      Script.ARMENIAN -> base == "hy"
      Script.ETHIOPIC -> base == "am"
      Script.LATIN -> code.contains("latn") || code == "ku-kurmanji" ||
        base in setOf(
          "en", "es", "it", "pt", "fr", "de", "nl", "sv", "no", "da", "is", "af",
          "pl", "cs", "sk", "hr", "bs", "sl", "hu", "fi", "et", "ro", "sq", "lt", "lv",
          "id", "ms", "vi", "tr", "az", "tk"
        )
    }
  }

  /**
   * Returns a candidate matching the dominant Unicode script in the tail of [textBeforeCursor],
   * or null when the text is empty, ambiguous across multiple scripts, or matches no candidate.
   * With [hinglish], Latin text says nothing when Hindi is a candidate, because Hindi is written that way too.
   */
  fun inferCandidate(
    textBeforeCursor: String?,
    candidates: List<LanguageChoice>,
    hinglish: Boolean = false
  ): LanguageChoice? {
    if (textBeforeCursor.isNullOrBlank() || candidates.isEmpty()) return null
    val tail = textBeforeCursor.trimEnd().takeLast(64)
    val counts = LinkedHashMap<Script, Int>()
    var total = 0
    for (ch in tail) {
      val s = scriptOf(ch) ?: continue
      counts[s] = (counts[s] ?: 0) + 1
      total++
    }
    if (total < 3) return null

    // Japanese mixes Kana and Han; Kana unambiguously identifies Japanese over Chinese.
    val dominant = if ((counts[Script.JAPANESE_KANA] ?: 0) >= 2) {
      Script.JAPANESE_KANA
    } else {
      val best = counts.maxByOrNull { it.value } ?: return null
      if (best.value.toFloat() / total.toFloat() < 0.65f) return null
      best.key
    }

    if (hinglish && dominant == Script.LATIN && candidates.any { Hinglish.appliesTo(it.code) }) return null
    val matching = candidates.filter { matchesScript(it, dominant) }
    return matching.firstOrNull()
  }

  /**
   * When TinyLID predicts a base language that has multiple script variants among [candidates]
   * (e.g. `uz-Latn` vs `uz-Cyrl`, `sr` vs `sr_latn`), uses [textBeforeCursor] to pick the variant
   * matching the field's existing script.
   */
  fun disambiguateScriptVariant(
    matched: LanguageChoice,
    candidates: List<LanguageChoice>,
    textBeforeCursor: String?
  ): LanguageChoice {
    if (textBeforeCursor.isNullOrBlank()) return matched
    val base = matched.code.lowercase().substringBefore('-').substringBefore('_')
    val variants = candidates.filter {
      it.code.lowercase().substringBefore('-').substringBefore('_') == base
    }
    if (variants.size <= 1) return matched
    return inferCandidate(textBeforeCursor, variants) ?: matched
  }
}

/** Bounded in-memory map remembering the last detected language per foreground app package. */
internal class AppLanguageMemory(private val maxEntries: Int = 32) {
  private val map = object : LinkedHashMap<String, String>(maxEntries, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
      size > maxEntries
  }

  @Synchronized
  fun record(packageName: String?, langCode: String?) {
    if (packageName.isNullOrBlank() || langCode.isNullOrBlank()) return
    if (langCode.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) return
    map[packageName] = langCode
  }

  @Synchronized
  fun recall(packageName: String?): String? {
    if (packageName.isNullOrBlank()) return null
    return map[packageName]
  }

  @Synchronized
  fun clear() {
    map.clear()
  }
}
