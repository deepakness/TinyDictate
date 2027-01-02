package expo.modules.tinyasr.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationFieldTest {
  @Test
  fun tellsFieldsApart() {
    fun field(type: Int, id: Int = 1) = EditorInfo().apply {
      packageName = "app"
      fieldId = id
      inputType = type
    }
    val text = InputType.TYPE_CLASS_TEXT
    val first = FieldIdentity(field(text))
    assertTrue(first == FieldIdentity(field(text or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)))
    assertFalse(first == FieldIdentity(field(text, id = 2)))
    assertFalse(first == FieldIdentity(field(text or InputType.TYPE_TEXT_VARIATION_PASSWORD)))
  }

  @Test
  fun onlyFieldsForWordsTakeDictation() {
    val text = InputType.TYPE_CLASS_TEXT
    assertTrue(takesDictation(text))
    assertTrue(takesDictation(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
    assertTrue(takesDictation(text or InputType.TYPE_TEXT_VARIATION_URI))
    assertFalse(takesDictation(InputType.TYPE_NULL))
    assertFalse(takesDictation(InputType.TYPE_CLASS_PHONE))
    for (variation in listOf(
      InputType.TYPE_TEXT_VARIATION_PASSWORD,
      InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
      InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    )) {
      assertFalse(takesDictation(text or variation))
      assertTrue(isPasswordType(text or variation))
    }
    assertTrue(isPasswordType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
    assertFalse(isPasswordType(InputType.TYPE_CLASS_NUMBER))
  }
}
