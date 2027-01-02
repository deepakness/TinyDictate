package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HinglishTest {
  private fun check(hindi: String, latin: String) = assertEquals(latin, Hinglish.romanize(hindi))

  @Test
  fun `writes mixed sentences the way people type them`() {
    check("कल की meeting का link मुझे email कर देना।", "kal ki meeting ka link mujhe email kar dena.")
    check("मैं आज office जा रहा हूँ, traffic बहुत ज़्यादा है.", "main aaj office jaa raha hoon, traffic bahut zyada hai.")
    check("प्लीज मेरा ऑर्डर कैंसिल कर दो, मुझे रिफंड चाहिए.", "please mera order cancel kar do, mujhe refund chahiye.")
    check("हम लोग weekend पर movie देखने जाएंगे.", "hum log weekend par movie dekhne jayenge.")
    check("मेरे फ़ोन की बैटरी खत्म हो रही है.", "mere phone ki battery khatam ho rahi hai.")
  }

  @Test
  fun `Hindi words that look like English ones stay Hindi`() {
    check("मेरे पास नौकरी है", "mere paas naukri hai")
    check("गुड़ good गुड", "gud good good")
    check("अगले मोड़ पर", "agle mod par")
    check("गाड़ी गा\u095Cी", "gaadi gaadi")
    check("गाना बस चल रहा है", "gana bas chal raha hai")
  }

  @Test
  fun `leaves out the vowels that are not said`() {
    check("करना", "karna")
    check("लड़का", "ladka")
    check("राज्य", "rajya")
    check("ज्ञान", "gyan")
    check("स्वच्छ", "swacch")
    check("दोस्तों", "doston")
  }

  @Test
  fun `different ways to write a word give the same result`() {
    for (word in listOf("हिन्दी", "हिंदी")) check(word, "hindi")
    for (word in listOf("फ़ोन", "फोन", "\u095Eोन")) check(word, "phone")
    for (word in listOf("हाँ", "हां")) check(word, "haan")
    check("ज़मीन \u095Bमीन", "zamin zamin")
  }

  @Test
  fun `acronyms and plurals`() {
    check("जीएसटी और एसएमएस", "GST aur SMS")
    check("पीडीएफ", "PDF")
    check("कार्ड्स, मीटिंग्स, फोटोज", "cards, meetings, photos")
  }

  @Test
  fun `everything that is not Devanagari stays as it is`() {
    check("Hello, GitHub PR 123! 👋🏽", "Hello, GitHub PR 123! 👋🏽")
    check("  १२३\n\nठीक है", "  123\n\ntheek hai")
    check("", "")
  }

  @Test
  fun `never leaves Devanagari behind`() {
    val letters = ('\u0900'..'\u097F').joinToString("")
    for (ch in letters) assertFalse(Hinglish.romanize("क$ch").contains('क'))
    assertTrue(Hinglish.romanize("ऱ्हस्व श्रृंखला दुःख क्षमा ॐ").none { it in '\u0905'..'\u0939' })
  }

  @Test
  fun `only for Hindi`() {
    assertTrue(Hinglish.appliesTo("hi"))
    assertTrue(Hinglish.appliesTo("hi-Deva"))
    assertFalse(Hinglish.appliesTo("mr"))
    assertFalse(Hinglish.appliesTo("hr"))
  }

  @Test
  fun `is used when it is turned on and the language is Hindi`() {
    val off = DictationSettings(preferredLanguages = listOf("hi-mr-ur.tzf:hi"))
    val on = off.copy(hinglish = true)
    assertFalse(Hinglish.isWanted(off, "hi"))
    assertTrue(Hinglish.isWanted(on, "hi"))
    assertFalse(Hinglish.isWanted(on, "mr"))
    assertTrue(Hinglish.isWanted(on, "auto"))
    assertFalse(Hinglish.isWanted(on.copy(preferredLanguages = listOf("hi-mr-ur.tzf:hi", "hi-mr-ur.tzf:mr")), "auto"))
    assertFalse(Hinglish.isWanted(on.copy(preferredLanguages = listOf("en.tzf:en")), null))
  }
}
