package expo.modules.tinyasr.engine

import android.content.Context
import android.content.SharedPreferences

data class DictationSettings(
  val activePackFile: String = "en.tzf",
  val activeLanguage: String = "auto",
  val activeEngine: String = ENGINE_TINYASR,
  val fileEngine: String = ENGINE_AUTO,
  val autoStartListening: Boolean = true,
  val autoSwitchBack: Boolean = false,
  val autoStopOnSilence: Boolean = true,
  val autoSwitchLanguageMidDictation: Boolean = true,
  val beamWidth: Int = 4,
  val enableParagraphs: Boolean = true,
  val hapticFeedback: Boolean = true,
  val idleUnloadSeconds: Int = 60,
  val onboardingCompleted: Boolean = false,
  val themeMode: String = "system",
  val preferredLanguages: List<String> = emptyList(),
  val lastDetectedLanguage: String = "",
  val customWords: String = "",
  /** Hindi is written in Latin letters. */
  val hinglish: Boolean = false,
  /** The person agreed to what the floating button uses the accessibility service for. */
  val floatingButtonAgreed: Boolean = false
) {
  fun toMap(): Map<String, Any> = mapOf(
    "activePackFile" to activePackFile,
    "activeLanguage" to activeLanguage,
    "activeEngine" to activeEngine,
    "fileEngine" to fileEngine,
    "autoStartListening" to autoStartListening,
    "autoSwitchBack" to autoSwitchBack,
    "autoStopOnSilence" to autoStopOnSilence,
    "autoSwitchLanguageMidDictation" to autoSwitchLanguageMidDictation,
    "beamWidth" to beamWidth,
    "enableParagraphs" to enableParagraphs,
    "hapticFeedback" to hapticFeedback,
    "idleUnloadSeconds" to idleUnloadSeconds,
    "onboardingCompleted" to onboardingCompleted,
    "themeMode" to themeMode,
    "preferredLanguages" to preferredLanguages,
    "lastDetectedLanguage" to lastDetectedLanguage,
    "customWords" to customWords,
    "hinglish" to hinglish,
    "floatingButtonAgreed" to floatingButtonAgreed
  )

  companion object {
    const val LANG_AUTO = "auto"
    const val ENGINE_TINYASR = "tinyasr"
    const val ENGINE_AUTO = "auto"
    private const val PREFS_NAME = "tinydictate_prefs"
    private const val KEY_ACTIVE_PACK = "active_pack_file"
    private const val KEY_ACTIVE_LANG = "active_language"
    private const val KEY_ACTIVE_ENGINE = "active_engine"
    private const val KEY_FILE_ENGINE = "file_engine"
    private const val KEY_AUTO_START = "auto_start_listening"
    private const val KEY_AUTO_SWITCH_BACK = "auto_switch_back"
    private const val KEY_AUTO_STOP_SILENCE = "auto_stop_on_silence"
    private const val KEY_AUTO_SWITCH_MID = "auto_switch_language_mid_dictation"
    private const val KEY_BEAM_WIDTH = "beam_width"
    private const val KEY_ENABLE_PARAGRAPHS = "enable_paragraphs"
    private const val KEY_HAPTIC = "haptic_feedback"
    private const val KEY_IDLE_UNLOAD = "idle_unload_seconds"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_PREFERRED_LANGUAGES = "preferred_languages"
    private const val KEY_LAST_DETECTED_LANG = "last_detected_language"
    private const val KEY_CUSTOM_WORDS = "custom_words"
    private const val KEY_HINGLISH = "hinglish"
    private const val KEY_FLOATING_BUTTON_AGREED = "floating_button_agreed"

    private fun prefs(context: Context): SharedPreferences =
      context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun normalizeThemeMode(raw: String?): String = when (raw?.lowercase()) {
      "light" -> "light"
      "dark" -> "dark"
      else -> "system"
    }

    private fun parseList(raw: String?): List<String> {
      if (raw.isNullOrBlank()) return emptyList()
      return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun load(context: Context): DictationSettings {
      val p = prefs(context)
      return DictationSettings(
        activePackFile = p.getString(KEY_ACTIVE_PACK, "en.tzf") ?: "en.tzf",
        activeLanguage = p.getString(KEY_ACTIVE_LANG, LANG_AUTO) ?: LANG_AUTO,
        activeEngine = p.getString(KEY_ACTIVE_ENGINE, ENGINE_TINYASR) ?: ENGINE_TINYASR,
        fileEngine = p.getString(KEY_FILE_ENGINE, ENGINE_AUTO) ?: ENGINE_AUTO,
        autoStartListening = p.getBoolean(KEY_AUTO_START, true),
        autoSwitchBack = p.getBoolean(KEY_AUTO_SWITCH_BACK, false),
        autoStopOnSilence = p.getBoolean(KEY_AUTO_STOP_SILENCE, true),
        autoSwitchLanguageMidDictation = p.getBoolean(KEY_AUTO_SWITCH_MID, true),
        beamWidth = p.getInt(KEY_BEAM_WIDTH, 4).coerceIn(1, 8),
        enableParagraphs = p.getBoolean(KEY_ENABLE_PARAGRAPHS, true),
        hapticFeedback = p.getBoolean(KEY_HAPTIC, true),
        idleUnloadSeconds = p.getInt(KEY_IDLE_UNLOAD, 60).coerceIn(15, 600),
        onboardingCompleted = p.getBoolean(KEY_ONBOARDING_COMPLETED, false),
        themeMode = normalizeThemeMode(p.getString(KEY_THEME_MODE, "system")),
        preferredLanguages = parseList(p.getString(KEY_PREFERRED_LANGUAGES, "")),
        lastDetectedLanguage = p.getString(KEY_LAST_DETECTED_LANG, "") ?: "",
        customWords = p.getString(KEY_CUSTOM_WORDS, "") ?: "",
        hinglish = p.getBoolean(KEY_HINGLISH, false),
        floatingButtonAgreed = p.getBoolean(KEY_FLOATING_BUTTON_AGREED, false)
      )
    }

    fun update(context: Context, patch: Map<String, Any?>): DictationSettings {
      val current = load(context)
      val patchedPreferred = when (val raw = patch["preferredLanguages"]) {
        is List<*> -> raw.mapNotNull { it?.toString()?.trim() }.filter { it.isNotEmpty() }.distinct()
        is String -> parseList(raw)
        else -> current.preferredLanguages
      }
      val next = current.copy(
        activePackFile = (patch["activePackFile"] as? String) ?: current.activePackFile,
        activeLanguage = (patch["activeLanguage"] as? String) ?: current.activeLanguage,
        activeEngine = (patch["activeEngine"] as? String)?.ifBlank { ENGINE_TINYASR } ?: current.activeEngine,
        fileEngine = (patch["fileEngine"] as? String)?.ifBlank { ENGINE_AUTO } ?: current.fileEngine,
        autoStartListening = (patch["autoStartListening"] as? Boolean) ?: current.autoStartListening,
        autoSwitchBack = (patch["autoSwitchBack"] as? Boolean) ?: current.autoSwitchBack,
        autoStopOnSilence = (patch["autoStopOnSilence"] as? Boolean) ?: current.autoStopOnSilence,
        autoSwitchLanguageMidDictation = (patch["autoSwitchLanguageMidDictation"] as? Boolean)
          ?: current.autoSwitchLanguageMidDictation,
        beamWidth = ((patch["beamWidth"] as? Number)?.toInt() ?: current.beamWidth).coerceIn(1, 8),
        enableParagraphs = (patch["enableParagraphs"] as? Boolean) ?: current.enableParagraphs,
        hapticFeedback = (patch["hapticFeedback"] as? Boolean) ?: current.hapticFeedback,
        idleUnloadSeconds = ((patch["idleUnloadSeconds"] as? Number)?.toInt()
          ?: current.idleUnloadSeconds).coerceIn(15, 600),
        onboardingCompleted = (patch["onboardingCompleted"] as? Boolean) ?: current.onboardingCompleted,
        themeMode = if (patch.containsKey("themeMode")) {
          normalizeThemeMode(patch["themeMode"] as? String)
        } else {
          current.themeMode
        },
        preferredLanguages = patchedPreferred,
        lastDetectedLanguage = (patch["lastDetectedLanguage"] as? String) ?: current.lastDetectedLanguage,
        customWords = (patch["customWords"] as? String) ?: current.customWords,
        hinglish = (patch["hinglish"] as? Boolean) ?: current.hinglish,
        floatingButtonAgreed = (patch["floatingButtonAgreed"] as? Boolean) ?: current.floatingButtonAgreed
      )
      prefs(context).edit()
        .putString(KEY_ACTIVE_PACK, next.activePackFile)
        .putString(KEY_ACTIVE_LANG, next.activeLanguage)
        .putString(KEY_ACTIVE_ENGINE, next.activeEngine)
        .putString(KEY_FILE_ENGINE, next.fileEngine)
        .putBoolean(KEY_AUTO_START, next.autoStartListening)
        .putBoolean(KEY_AUTO_SWITCH_BACK, next.autoSwitchBack)
        .putBoolean(KEY_AUTO_STOP_SILENCE, next.autoStopOnSilence)
        .putBoolean(KEY_AUTO_SWITCH_MID, next.autoSwitchLanguageMidDictation)
        .putInt(KEY_BEAM_WIDTH, next.beamWidth)
        .putBoolean(KEY_ENABLE_PARAGRAPHS, next.enableParagraphs)
        .putBoolean(KEY_HAPTIC, next.hapticFeedback)
        .putInt(KEY_IDLE_UNLOAD, next.idleUnloadSeconds)
        .putBoolean(KEY_ONBOARDING_COMPLETED, next.onboardingCompleted)
        .putString(KEY_THEME_MODE, next.themeMode)
        .putString(KEY_PREFERRED_LANGUAGES, next.preferredLanguages.joinToString(","))
        .putString(KEY_LAST_DETECTED_LANG, next.lastDetectedLanguage)
        .putString(KEY_CUSTOM_WORDS, next.customWords)
        .putBoolean(KEY_HINGLISH, next.hinglish)
        .putBoolean(KEY_FLOATING_BUTTON_AGREED, next.floatingButtonAgreed)
        .apply()
      return next
    }
  }
}
