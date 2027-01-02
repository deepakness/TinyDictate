package expo.modules.tinyasr.ime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.ContextCompat
import expo.modules.tinyasr.R
import expo.modules.tinyasr.engine.DictationSettings
import expo.modules.tinyasr.engine.ModelManager
import expo.modules.tinyasr.engine.SherpaCatalogNative

/** What has to be done in the app before anything can be dictated. */
internal enum class MissingSetup(val title: Int, val action: Int, val route: String) {
  MODEL(R.string.td_notice_model_title, R.string.td_notice_model_action, "languages"),
  MICROPHONE(R.string.td_notice_mic_title, R.string.td_notice_mic_action, "onboarding?from=microphone");

  companion object {
    fun find(context: Context, models: ModelManager): MissingSetup? {
      val extraModelReady = SherpaCatalogNative.find(DictationSettings.load(context).activeEngine)
        ?.let { models.hasSherpaModel(it.id) } == true
      val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
      return when {
        (!models.hasAnySpeechPack() && !extraModelReady) || !models.hasVad() -> MODEL
        !micGranted -> MICROPHONE
        else -> null
      }
    }
  }
}

internal fun Context.openTinyDictate(route: String) {
  startActivity(
    Intent(Intent.ACTION_VIEW, Uri.parse("tinydictate:///$route")).apply {
      setPackage(packageName)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
  )
}

internal fun isPasswordField(info: EditorInfo?): Boolean = info != null && isPasswordType(info.inputType)

internal fun isPasswordType(type: Int): Boolean {
  val variation = type and InputType.TYPE_MASK_VARIATION
  return when (type and InputType.TYPE_MASK_CLASS) {
    InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
      variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
      variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
    else -> false
  }
}

/** Tells fields apart. Some apps move to another field without saying that the first one is finished. */
internal data class FieldIdentity(val app: String?, val id: Int, val name: String?, val kind: Int) {
  constructor(info: EditorInfo) : this(
    info.packageName,
    info.fieldId,
    info.fieldName,
    // Without the flags, which apps change while someone types.
    info.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)
  )
}

/** A field for words, not for numbers, dates or passwords. */
internal fun takesDictation(type: Int): Boolean =
  type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT && !isPasswordType(type)
