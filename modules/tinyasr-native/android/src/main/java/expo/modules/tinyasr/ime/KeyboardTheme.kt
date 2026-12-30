package expo.modules.tinyasr.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import expo.modules.tinyasr.engine.DictationSettings

/** Colors for the voice keyboard. Mirrors `src/theme/palette.ts` in the companion app. */
internal data class KeyboardTheme(
  val isDark: Boolean,
  val background: Int,
  val key: Int,
  val keyQuiet: Int,
  val text: Int,
  val textMuted: Int,
  val accent: Int,
  val onAccent: Int,
  val danger: Int,
  val ripple: Int
) {
  companion object {
    private val LIGHT = KeyboardTheme(
      isDark = false,
      background = Color.parseColor("#ECEEF3"),
      key = Color.parseColor("#FFFFFF"),
      keyQuiet = Color.parseColor("#DDE1E9"),
      text = Color.parseColor("#14171F"),
      textMuted = Color.parseColor("#5B6270"),
      accent = Color.parseColor("#2F50D8"),
      onAccent = Color.parseColor("#FFFFFF"),
      danger = Color.parseColor("#C62F2F"),
      ripple = Color.parseColor("#1F14171F")
    )

    private val DARK = KeyboardTheme(
      isDark = true,
      background = Color.parseColor("#12151D"),
      key = Color.parseColor("#262B37"),
      keyQuiet = Color.parseColor("#1C202A"),
      text = Color.parseColor("#F1F3F8"),
      textMuted = Color.parseColor("#9AA2B4"),
      accent = Color.parseColor("#9DB1FF"),
      onAccent = Color.parseColor("#0E1536"),
      danger = Color.parseColor("#FF9A93"),
      ripple = Color.parseColor("#2EF1F3F8")
    )

    fun resolve(context: Context): KeyboardTheme {
      val isDark = when (DictationSettings.load(context).themeMode) {
        "light" -> false
        "dark" -> true
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
          Configuration.UI_MODE_NIGHT_YES
      }
      return if (isDark) DARK else LIGHT
    }
  }
}
