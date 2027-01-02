package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScriptPriorTest {
  private val en = LanguageChoice("en-ru-uk.tzf", "en", "English")
  private val hi = LanguageChoice("hi-mr-ur.tzf", "hi", "Hindi")
  private val ru = LanguageChoice("en-ru-uk.tzf", "ru", "Russian")
  private val ja = LanguageChoice("ja.tzf", "ja", "Japanese")
  private val zh = LanguageChoice("zh.tzf", "zh-Hans", "Chinese (Simplified)")
  private val uzLatn = LanguageChoice("uz.tzf", "uz-Latn", "Uzbek (Latin)")
  private val uzCyrl = LanguageChoice("uz.tzf", "uz-Cyrl", "Uzbek (Cyrillic)")

  @Test
  fun infersDominantScriptFromFieldText() {
    val candidates = listOf(en, hi, ru, ja, zh)
    assertEquals(hi, ScriptPrior.inferCandidate("आज मौसम बहुत अच्छा है", candidates))
    assertEquals(ru, ScriptPrior.inferCandidate("Привет, как дела?", candidates))
    assertEquals(ja, ScriptPrior.inferCandidate("今日はいい天気ですね", candidates))
    assertEquals(en, ScriptPrior.inferCandidate("See you at the office tomorrow", candidates))
    assertNull(ScriptPrior.inferCandidate("Hi", candidates))
    assertNull(ScriptPrior.inferCandidate("12345 !!!", candidates))
  }

  @Test
  fun disambiguatesSameSoundScriptVariants() {
    val candidates = listOf(en, uzLatn, uzCyrl)
    assertEquals(
      uzCyrl,
      ScriptPrior.disambiguateScriptVariant(uzLatn, candidates, "Салом дўстлар")
    )
    assertEquals(
      uzLatn,
      ScriptPrior.disambiguateScriptVariant(uzCyrl, candidates, "Salom do'stlar")
    )
  }

  @Test
  fun appLanguageMemoryEvictsLeastRecentlyUsedAndIgnoresAuto() {
    val mem = AppLanguageMemory(maxEntries = 2)
    mem.record("com.whatsapp", "hi")
    mem.record("com.slack", "en")
    mem.record("com.notes", "auto")
    assertNull(mem.recall("com.notes"))
    assertEquals("hi", mem.recall("com.whatsapp")) // touches whatsapp as most recent
    mem.record("com.telegram", "ru") // evicts slack
    assertNull(mem.recall("com.slack"))
    assertEquals("hi", mem.recall("com.whatsapp"))
    assertEquals("ru", mem.recall("com.telegram"))
  }

  @Test
  fun latinTextDoesNotRuleOutHindiThatIsWrittenInLatin() {
    val candidates = listOf(LanguageChoice("en.tzf", "en", "English"), LanguageChoice("hi-mr-ur.tzf", "hi", "Hindi"))
    val text = "kal ki meeting ka link bhej do"
    assertEquals("en", ScriptPrior.inferCandidate(text, candidates)?.code)
    assertNull(ScriptPrior.inferCandidate(text, candidates, hinglish = true))
    assertEquals("hi", ScriptPrior.inferCandidate("कल की मीटिंग", candidates, hinglish = true)?.code)
    assertEquals("en", ScriptPrior.inferCandidate(text, candidates.take(1), hinglish = true)?.code)
  }
}
