package expo.modules.tinyasr.engine

import android.content.Context
import android.content.SharedPreferences

data class DictationSettings(
  val activePackFile: String = "en-ru-uk.tzf",
  val activeLanguage: String = "auto",
  val autoStartListening: Boolean = true,
  val autoSwitchBack: Boolean = false,
  val autoStopOnSilence: Boolean = true,
  val beamWidth: Int = 4,
  val enableParagraphs: Boolean = true,
  val hapticFeedback: Boolean = true,
  val idleUnloadSeconds: Int = 60,
  val onboardingCompleted: Boolean = false,
  val themeMode: String = "system",
  val preferredLanguages: List<String> = emptyList()
) {
  fun toMap(): Map<String, Any> = mapOf(
    "activePackFile" to activePackFile,
    "activeLanguage" to activeLanguage,
    "autoStartListening" to autoStartListening,
    "autoSwitchBack" to autoSwitchBack,
    "autoStopOnSilence" to autoStopOnSilence,
    "beamWidth" to beamWidth,
    "enableParagraphs" to enableParagraphs,
    "hapticFeedback" to hapticFeedback,
    "idleUnloadSeconds" to idleUnloadSeconds,
    "onboardingCompleted" to onboardingCompleted,
    "themeMode" to themeMode,
    "preferredLanguages" to preferredLanguages
  )

  companion object {
    const val LANG_AUTO = "auto"
    private const val PREFS_NAME = "tinydictate_prefs"
    private const val KEY_ACTIVE_PACK = "active_pack_file"
    private const val KEY_ACTIVE_LANG = "active_language"
    private const val KEY_AUTO_START = "auto_start_listening"
    private const val KEY_AUTO_SWITCH_BACK = "auto_switch_back"
    private const val KEY_AUTO_STOP_SILENCE = "auto_stop_on_silence"
    private const val KEY_BEAM_WIDTH = "beam_width"
    private const val KEY_ENABLE_PARAGRAPHS = "enable_paragraphs"
    private const val KEY_HAPTIC = "haptic_feedback"
    private const val KEY_IDLE_UNLOAD = "idle_unload_seconds"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_PREFERRED_LANGUAGES = "preferred_languages"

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
        activePackFile = p.getString(KEY_ACTIVE_PACK, "en-ru-uk.tzf") ?: "en-ru-uk.tzf",
        activeLanguage = p.getString(KEY_ACTIVE_LANG, LANG_AUTO) ?: LANG_AUTO,
        autoStartListening = p.getBoolean(KEY_AUTO_START, true),
        autoSwitchBack = p.getBoolean(KEY_AUTO_SWITCH_BACK, false),
        autoStopOnSilence = p.getBoolean(KEY_AUTO_STOP_SILENCE, true),
        beamWidth = p.getInt(KEY_BEAM_WIDTH, 4).coerceIn(1, 8),
        enableParagraphs = p.getBoolean(KEY_ENABLE_PARAGRAPHS, true),
        hapticFeedback = p.getBoolean(KEY_HAPTIC, true),
        idleUnloadSeconds = p.getInt(KEY_IDLE_UNLOAD, 60).coerceIn(15, 600),
        onboardingCompleted = p.getBoolean(KEY_ONBOARDING_COMPLETED, false),
        themeMode = normalizeThemeMode(p.getString(KEY_THEME_MODE, "system")),
        preferredLanguages = parseList(p.getString(KEY_PREFERRED_LANGUAGES, ""))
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
        autoStartListening = (patch["autoStartListening"] as? Boolean) ?: current.autoStartListening,
        autoSwitchBack = (patch["autoSwitchBack"] as? Boolean) ?: current.autoSwitchBack,
        autoStopOnSilence = (patch["autoStopOnSilence"] as? Boolean) ?: current.autoStopOnSilence,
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
        preferredLanguages = patchedPreferred
      )
      prefs(context).edit()
        .putString(KEY_ACTIVE_PACK, next.activePackFile)
        .putString(KEY_ACTIVE_LANG, next.activeLanguage)
        .putBoolean(KEY_AUTO_START, next.autoStartListening)
        .putBoolean(KEY_AUTO_SWITCH_BACK, next.autoSwitchBack)
        .putBoolean(KEY_AUTO_STOP_SILENCE, next.autoStopOnSilence)
        .putInt(KEY_BEAM_WIDTH, next.beamWidth)
        .putBoolean(KEY_ENABLE_PARAGRAPHS, next.enableParagraphs)
        .putBoolean(KEY_HAPTIC, next.hapticFeedback)
        .putInt(KEY_IDLE_UNLOAD, next.idleUnloadSeconds)
        .putBoolean(KEY_ONBOARDING_COMPLETED, next.onboardingCompleted)
        .putString(KEY_THEME_MODE, next.themeMode)
        .putString(KEY_PREFERRED_LANGUAGES, next.preferredLanguages.joinToString(","))
        .apply()
      return next
    }
  }
}
