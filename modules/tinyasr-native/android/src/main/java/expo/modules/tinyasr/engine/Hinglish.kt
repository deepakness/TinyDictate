package expo.modules.tinyasr.engine

/**
 * Writes Hindi in Latin letters the way people type it: "कल की meeting" becomes "kal ki meeting".
 *
 * The Hindi model already writes many English words in Latin letters, so only the Devanagari words
 * are converted. Common words come from [HinglishWords]; the rest is spelled by sound.
 */
object Hinglish {
  const val LABEL = "Hinglish"

  /** The spelling only applies to Hindi. Marathi uses the same script but other rules. */
  fun appliesTo(languageCode: String): Boolean =
    languageCode.substringBefore('-').substringBefore('_').equals("hi", ignoreCase = true)

  /** Whether text that was recognized in [languageCode] should be written in Latin letters. */
  fun isWanted(settings: DictationSettings, languageCode: String?): Boolean {
    if (!settings.hinglish) return false
    if (!languageCode.isNullOrBlank() && !languageCode.equals(DictationSettings.LANG_AUTO, ignoreCase = true)) {
      return appliesTo(languageCode)
    }
    // Some models do not say which language they heard.
    val codes = settings.preferredLanguages.map { it.substringAfter(':') }
    return codes.any(::appliesTo) && codes.none { it.equals("mr", ignoreCase = true) }
  }

  fun romanize(text: String): String {
    if (text.none { it in DEVANAGARI }) return text
    val out = StringBuilder(text.length + 8)
    val word = StringBuilder()
    fun flush() {
      if (word.isNotEmpty()) out.append(romanizeWord(word.toString()))
      word.setLength(0)
    }
    for (ch in text) {
      when {
        ch == '।' || ch == '॥' -> { flush(); out.append('.') }
        ch in '०'..'९' -> { flush(); out.append('0' + (ch - '०')) }
        ch == '॰' -> { flush(); out.append('.') }
        ch in DEVANAGARI -> word.append(ch)
        (ch == ZWNJ || ch == ZWJ) && word.isNotEmpty() -> Unit
        else -> { flush(); out.append(ch) }
      }
    }
    flush()
    return out.toString()
  }

  private fun romanizeWord(word: String): String {
    val key = normalize(word)
    HinglishWords.find(key)?.let { return it }
    return acronym(key) ?: bySound(word)
  }

  /**
   * One spelling for words that are written in several ways: फ़ोन and फोन, हिन्दी and हिंदी, हाँ and हां.
   * The dot stays on ड़ and ढ़, which are other letters: मोड़ is a turn, and मोड is "mode".
   */
  internal fun normalize(word: String): String {
    val plain = StringBuilder(word.length)
    for (ch in word) {
      when (ch) {
        ZWNJ, ZWJ -> Unit
        NUKTA -> if (plain.lastOrNull() == 'ड' || plain.lastOrNull() == 'ढ') plain.append(ch)
        'ँ' -> plain.append('ं')
        '\u095C', '\u095D' -> plain.append(COMPOSED.getValue(ch)).append(NUKTA)
        in COMPOSED -> plain.append(COMPOSED.getValue(ch))
        else -> plain.append(ch)
      }
    }
    val out = StringBuilder(plain.length)
    var i = 0
    while (i < plain.length) {
      val next = plain.getOrNull(i + 2)
      if (i > 0 && next != null && plain[i + 1] == HALANT && NASAL_BEFORE[plain[i]]?.contains(next) == true) {
        out.append('ं')
        i += 2
      } else {
        out.append(plain[i++])
      }
    }
    return out.toString()
  }

  /** "जीएसटी" is the letters G, S and T. Two letters could be a word, so those are in the word list. */
  private fun acronym(key: String): String? {
    val out = StringBuilder()
    var i = 0
    while (i < key.length) {
      val name = LETTERS.firstOrNull { key.startsWith(it.first, i) } ?: return null
      out.append(name.second)
      i += name.first.length
    }
    return out.toString().takeIf { it.length >= 3 }
  }

  private class Syllable(val letter: Char, val consonant: String) {
    var vowel = ""
    /** The unwritten "a" after a consonant, which is often silent. */
    var inherent = false
    var nasal: Char? = null
    var breath = false
  }

  private fun bySound(word: String): String {
    val syllables = syllables(word)
    if (syllables.isEmpty()) return word
    dropSilentVowels(syllables)
    val out = StringBuilder()
    for ((i, s) in syllables.withIndex()) {
      val previous = syllables.getOrNull(i - 1)
      val next = syllables.getOrNull(i + 1)
      val last = next == null
      val joined = previous != null && previous.vowel.isEmpty() && previous.letter in CONSONANTS
      val joins = s.vowel.isEmpty() && next != null
      when {
        s.letter == 'ज' && joins && next?.letter == 'ञ' -> out.append("gy") // ज्ञान is said "gyan"
        s.letter == 'ञ' && joined && previous?.letter == 'ज' -> Unit
        s.letter == 'च' && joins && (next?.letter == 'छ' || next?.letter == 'च') -> out.append('c')
        s.letter == 'छ' && joined && previous?.letter == 'च' -> out.append("ch")
        s.letter == 'व' && joined && previous!!.letter in "सशकतद" -> out.append('w')
        s.letter == 'र' && s.vowel == "ri" -> out.append("") // श्रृ: the vowel already has the r
        else -> out.append(s.consonant)
      }
      out.append(s.vowel)
      if (last && s.nasal != null && s.vowel == "e") out.append('i') // करें: karein
      if (s.nasal != null) out.append(if (s.nasal == 'ं' && next != null && next.letter in "पफबभम") 'm' else 'n')
      if (s.breath) out.append('h')
    }
    return out.toString()
  }

  private fun syllables(word: String): MutableList<Syllable> {
    val out = ArrayList<Syllable>(word.length)
    for (raw in word) {
      val withDot = raw in COMPOSED
      val ch = COMPOSED[raw] ?: raw
      val last = out.lastOrNull()
      when {
        ch in CONSONANTS -> out.add(
          Syllable(ch, (if (withDot) DOTTED[ch] else null) ?: CONSONANTS.getValue(ch)).apply {
            vowel = "a"
            inherent = true
          }
        )
        ch in VOWELS -> out.add(Syllable(ch, "").apply { vowel = VOWELS.getValue(ch) })
        last == null -> Unit
        ch == NUKTA && last.letter in DOTTED && last.inherent -> {
          out[out.lastIndex] = Syllable(last.letter, DOTTED.getValue(last.letter)).apply {
            vowel = "a"
            inherent = true
          }
        }
        ch == HALANT -> { last.vowel = ""; last.inherent = false }
        ch in SIGNS -> { last.vowel = SIGNS.getValue(ch); last.inherent = false }
        ch == 'ं' || ch == 'ँ' -> last.nasal = ch
        ch == 'ः' -> last.breath = true
      }
    }
    return out
  }

  /** काम is "kaam", not "kama", and करना is "karna", not "karana". */
  private fun dropSilentVowels(s: List<Syllable>) {
    if (s.size < 2) return
    val last = s.last()
    if (last.inherent && last.nasal == null && s.count { it.vowel.isNotEmpty() } > 1) {
      // After two joined consonants it can often be heard: राज्य is "rajya".
      val before = s[s.size - 2]
      val heard = before.vowel.isEmpty() && last.letter in "यरवम" && before.letter != 'र'
      if (!heard) last.vowel = ""
    }
    for (i in s.size - 2 downTo 1) {
      val here = s[i]
      val next = s[i + 1]
      if (here.inherent && here.nasal == null && s[i - 1].vowel.isNotEmpty() &&
        next.vowel.isNotEmpty() && next.consonant.isNotEmpty()
      ) {
        here.vowel = ""
      }
    }
  }

  private val DEVANAGARI = '\u0900'..'\u097F'
  private const val HALANT = '\u094D'
  private const val NUKTA = '\u093C'
  private const val ZWNJ = '\u200C'
  private const val ZWJ = '\u200D'

  /** Letters with the dot built in, and the letter without it. */
  private val COMPOSED = mapOf(
    '\u0958' to 'क', '\u0959' to 'ख', '\u095A' to 'ग', '\u095B' to 'ज', '\u095C' to 'ड',
    '\u095D' to 'ढ', '\u095E' to 'फ', '\u095F' to 'य', '\u0929' to 'न', '\u0931' to 'र', '\u0934' to 'ळ'
  )

  private val CONSONANTS = mapOf(
    'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
    'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
    'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
    'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
    'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m",
    'य' to "y", 'र' to "r", 'ल' to "l", 'ळ' to "l", 'व' to "v",
    'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h"
  )
  private val DOTTED = mapOf(
    'क' to "q", 'ख' to "kh", 'ग' to "g", 'ज' to "z", 'ड' to "d", 'ढ' to "dh", 'फ' to "f", 'य' to "y"
  )
  private val VOWELS = mapOf(
    'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ऋ' to "ri",
    'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ऍ' to "e", 'ऎ' to "e", 'ऒ' to "o"
  )
  private val SIGNS = mapOf(
    'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'ृ' to "ri",
    'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e", 'ॆ' to "e", 'ॊ' to "o"
  )

  /** A nasal joined to a consonant made in the same place of the mouth is the same sound as a dot. */
  private val NASAL_BEFORE = mapOf(
    'ङ' to "कखगघ", 'ञ' to "चछजझ", 'ण' to "टठडढ", 'न' to "तथदधटठडढचछजझसशकग", 'म' to "पफबभ"
  )

  /** Names of the English letters, longest first so that "एफ" is not read as "ए". */
  private val LETTERS = listOf(
    "डब्ल्यू" to "W", "डब्लू" to "W", "क्यू" to "Q", "एक्स" to "X", "वाई" to "Y", "जेड" to "Z",
    "एफ" to "F", "एच" to "H", "आई" to "I", "एल" to "L", "एम" to "M", "एन" to "N", "आर" to "R",
    "एस" to "S", "बी" to "B", "सी" to "C", "डी" to "D", "जी" to "G", "जे" to "J", "के" to "K",
    "पी" to "P", "टी" to "T", "यू" to "U", "वी" to "V", "ए" to "A", "ई" to "E", "ओ" to "O"
  )
}
