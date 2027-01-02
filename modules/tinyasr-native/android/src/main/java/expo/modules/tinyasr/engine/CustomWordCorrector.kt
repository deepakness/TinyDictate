package expo.modules.tinyasr.engine

/**
 * Lightweight, conservative post-ASR word/phrase corrector driven by the user's "My words" list.
 *
 * TinyASR already biases its beam search natively via `tinyasr_session_set_context`; this extends
 * "My words" to Sherpa-ONNX models (Whisper, Moonshine, Parakeet, SenseVoice, Canary, GigaAM)
 * without risking false replacements on unrelated common words.
 */
object CustomWordCorrector {
  private data class Entry(
    val canonical: String,
    val normalized: String,
    val words: List<String>
  )

  fun parseCustomWords(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split(',', '\n', ';')
      .map { it.trim() }
      .filter { it.length >= 3 }
      .distinctBy { it.lowercase() }
  }

  /**
   * Applies custom-word corrections to [text]. Only replaces a token (or adjacent 2-word split
   * like "kuber netes" -> "Kubernetes") when normalized edit distance is very small relative to
   * word length, preserving surrounding punctuation.
   */
  fun apply(text: String, rawCustomWords: String?): String {
    if (text.isBlank()) return text
    val terms = parseCustomWords(rawCustomWords)
    if (terms.isEmpty()) return text

    val entries = terms.map { term ->
      val norm = normalize(term)
      Entry(term, norm, term.split(Regex("\\s+")).filter { it.isNotEmpty() })
    }.filter { it.normalized.length >= 3 }
    if (entries.isEmpty()) return text

    val singleWordEntries = entries.filter { it.words.size == 1 }
    val multiWordEntries = entries.filter { it.words.size >= 2 }.sortedByDescending { it.words.size }

    val tokens = text.split(Regex("(?<=\\s)|(?=\\s+)")).toMutableList()
    val wordIndices = tokens.indices.filter { !tokens[it].isBlank() }
    if (wordIndices.isEmpty()) return text

    // 1. Multi-word phrase matches (and joined single-word splits, e.g. "kuber netes" -> "Kubernetes")
    var wi = 0
    while (wi < wordIndices.size) {
      var replaced = false
      // Try multi-word entries first
      for (entry in multiWordEntries) {
        val span = entry.words.size
        if (wi + span > wordIndices.size) continue
        val startIdx = wordIndices[wi]
        val endIdx = wordIndices[wi + span - 1]
        val firstParts = splitPunctuation(tokens[startIdx])
        val lastParts = splitPunctuation(tokens[endIdx])
        val candidateWords = (0 until span).map { offset ->
          val tok = tokens[wordIndices[wi + offset]]
          splitPunctuation(tok).core
        }
        val candJoined = normalize(candidateWords.joinToString(" "))
        val targetJoined = normalize(entry.words.joinToString(" "))
        if (isCloseMatch(candJoined, targetJoined, allowMulti = true)) {
          tokens[startIdx] = firstParts.leading + entry.canonical + lastParts.trailing
          for (clearIdx in (startIdx + 1)..endIdx) tokens[clearIdx] = ""
          wi += span
          replaced = true
          break
        }
      }
      if (replaced) continue

      // Try 2-token split of a single long custom word (e.g. "kuber netes" -> "Kubernetes")
      if (wi + 1 < wordIndices.size) {
        val i0 = wordIndices[wi]
        val i1 = wordIndices[wi + 1]
        val p0 = splitPunctuation(tokens[i0])
        val p1 = splitPunctuation(tokens[i1])
        if (p0.trailing.isEmpty() && p1.leading.isEmpty() && p0.core.length >= 2 && p1.core.length >= 2) {
          val mergedNorm = normalize(p0.core + p1.core)
          val match = singleWordEntries.firstOrNull { entry ->
            entry.normalized.length >= 6 && isCloseMatch(mergedNorm, entry.normalized, allowMulti = false)
          }
          if (match != null) {
            tokens[i0] = p0.leading + match.canonical + p1.trailing
            for (clearIdx in (i0 + 1)..i1) tokens[clearIdx] = ""
            wi += 2
            continue
          }
        }
      }

      // 2. Single-token match
      val idx = wordIndices[wi]
      val parts = splitPunctuation(tokens[idx])
      val norm = normalize(parts.core)
      if (norm.length >= 3) {
        val best = singleWordEntries
          .mapNotNull { entry ->
            val d = editDistance(norm, entry.normalized)
            if (isCloseDistance(norm, entry.normalized, d)) entry to d else null
          }
          .minByOrNull { it.second }
          ?.first
        if (best != null) {
          tokens[idx] = parts.leading + best.canonical + parts.trailing
        }
      }
      wi++
    }

    return tokens.joinToString("")
  }

  private data class TokenParts(val leading: String, val core: String, val trailing: String)

  private fun isWordChar(c: Char): Boolean {
    if (c.isLetterOrDigit()) return true
    val type = Character.getType(c).toByte()
    return type == Character.NON_SPACING_MARK ||
      type == Character.COMBINING_SPACING_MARK ||
      type == Character.ENCLOSING_MARK
  }

  private fun splitPunctuation(token: String): TokenParts {
    var start = 0
    while (start < token.length && !isWordChar(token[start])) start++
    var end = token.length
    while (end > start && !isWordChar(token[end - 1])) end--
    return TokenParts(
      leading = token.substring(0, start),
      core = token.substring(start, end),
      trailing = token.substring(end)
    )
  }

  private fun normalize(s: String): String =
    s.lowercase().filter { isWordChar(it) || it == ' ' }.trim()

  private fun isCloseMatch(a: String, b: String, allowMulti: Boolean): Boolean {
    if (a.isEmpty() || b.isEmpty()) return false
    if (a == b) return true
    val maxLen = maxOf(a.length, b.length)
    val d = editDistance(a, b)
    return if (allowMulti) d <= (maxLen / 5).coerceIn(1, 2) else isCloseDistance(a, b, d)
  }

  private fun isCloseDistance(a: String, b: String, dist: Int): Boolean {
    if (dist == 0) return true
    val maxLen = maxOf(a.length, b.length)
    val minLen = minOf(a.length, b.length)
    // Short words (3-4 chars) only allow exact case fixes (dist=0) so we never corrupt common words.
    if (minLen < 5) return false
    // Must share the first letter to avoid unrelated substitutions (e.g. "price" vs "Priya").
    if (a.first() != b.first()) return false
    val allowed = when {
      maxLen >= 9 -> 2
      else -> 1
    }
    return dist <= allowed
  }

  internal fun editDistance(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
      curr[0] = i
      val ca = a[i - 1]
      for (j in 1..b.length) {
        val cost = if (ca == b[j - 1]) 0 else 1
        curr[j] = minOf(
          curr[j - 1] + 1,
          prev[j] + 1,
          prev[j - 1] + cost
        )
      }
      val tmp = prev
      prev = curr
      curr = tmp
    }
    return prev[b.length]
  }
}
