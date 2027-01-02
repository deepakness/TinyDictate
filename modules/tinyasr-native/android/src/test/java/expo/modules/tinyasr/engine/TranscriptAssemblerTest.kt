package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAssemblerTest {

  @Test
  fun streamingPartialThenCommitAndEou() {
    val assembler = TranscriptAssembler()

    val d1 = assembler.applyEventsJson(
      """[{"type":"partial","open":[{"text":"Hello","start":0.1,"end":0.4}],"tail":[{"text":"world","start":0.4,"end":0.8}]}]"""
    )
    assertEquals("", d1.newlyCommittedText)
    assertNull(d1.replacedAllCommittedText)
    assertEquals("Hello world", d1.currentPartialText)
    assertEquals("Hello world", d1.fullText)
    assertFalse(d1.endOfTurnDetected)

    val d2 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Hello,","start":0.1,"end":0.4},{"text":"world.","start":0.4,"end":0.8}]},{"type":"eou","at":1.2,"p":0.94}]"""
    )
    assertEquals("Hello, world.", d2.newlyCommittedText)
    assertEquals("", d2.currentPartialText)
    assertEquals("Hello, world.", d2.fullText)
    assertTrue(d2.endOfTurnDetected)
    assertEquals(0.94, d2.endOfTurnProbability, 0.001)
  }

  @Test
  fun joinsWithoutSpacesForCjkAndNewlines() {
    val assembler = TranscriptAssembler()

    val d1 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"你","start":0.0,"end":0.1},{"text":"好","start":0.1,"end":0.2,"join":true},{"text":"。","start":0.2,"end":0.3,"join":true}]}]"""
    )
    assertEquals("你好。", d1.newlyCommittedText)

    val d2 = assembler.applyEventsJson(
      """[{"type":"replace","words":[{"text":"First","start":0.0,"end":0.2},{"text":"paragraph.","start":0.2,"end":0.5},{"text":"\n\n","start":0.5,"end":0.5,"join":true},{"text":"Second","start":0.6,"end":0.8},{"text":"paragraph.","start":0.8,"end":1.0}]}]"""
    )
    assertEquals("First paragraph.\n\nSecond paragraph.", d2.replacedAllCommittedText)
    assertEquals("First paragraph.\n\nSecond paragraph.", d2.fullText)
  }

  @Test
  fun consecutiveCommitsAddSpaceBetweenSentences() {
    val assembler = TranscriptAssembler()

    val d1 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"First","start":0.0,"end":0.2},{"text":"sentence.","start":0.2,"end":0.5}]}]"""
    )
    assertEquals("First sentence.", d1.newlyCommittedText)

    val d2 = assembler.applyEventsJson(
      """[{"type":"partial","open":[{"text":"Second","start":0.6,"end":0.8}],"tail":[]}]"""
    )
    assertEquals(" Second", d2.currentPartialText)
    assertEquals("First sentence. Second", d2.fullText)

    val d3 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Second","start":0.6,"end":0.8},{"text":"one.","start":0.8,"end":1.0}]}]"""
    )
    assertEquals(" Second one.", d3.newlyCommittedText)
    assertEquals("First sentence. Second one.", d3.fullText)
  }

  @Test
  fun filePiecesFormattingWorks() {
    val json = """[[{"text":"Testing","start":0.0,"end":0.3},{"text":"one,","start":0.3,"end":0.6}],[{"text":"two,","start":0.7,"end":1.0},{"text":"three.","start":1.0,"end":1.4}]]"""
    assertEquals("Testing one, two, three.", TranscriptAssembler.formatFilePiecesJson(json))
  }

  @Test
  fun smartLeadingSpaceLogic() {
    assertFalse(TranscriptAssembler.needsLeadingSpace(null, "Hello"))
    assertFalse(TranscriptAssembler.needsLeadingSpace(' ', "Hello"))
    assertFalse(TranscriptAssembler.needsLeadingSpace('\n', "Hello"))
    assertFalse(TranscriptAssembler.needsLeadingSpace('(', "Hello"))
    assertTrue(TranscriptAssembler.needsLeadingSpace('.', "Hello"))
    assertTrue(TranscriptAssembler.needsLeadingSpace('a', "world"))
    assertFalse(TranscriptAssembler.needsLeadingSpace('a', ","))
    assertFalse(TranscriptAssembler.needsLeadingSpace('a', " world"))
  }

  @Test
  fun modelCatalogNativeMatching() {
    val installed = listOf("en-ru-uk.tzf", "hi-mr-ur.tzf")
    val hiMatch = ModelCatalogNative.findBestInstalledMatch("hi-IN", installed)
    assertEquals("hi-mr-ur.tzf", hiMatch?.packFile)
    assertEquals("hi", hiMatch?.code)

    val enMatch = ModelCatalogNative.findBestInstalledMatch("en_US", installed)
    assertEquals("en-ru-uk.tzf", enMatch?.packFile)
    assertEquals("en", enMatch?.code)

    val choices = ModelCatalogNative.getLanguageChoicesForPacks(installed)
    assertEquals(6, choices.size)
  }

  @Test
  fun openMaybeGzipHandlesBothGzipAndPlainStreams() {
    val payload = "TinyASR-test-model-header-payload-1234567890".toByteArray(Charsets.UTF_8)

    // 1. Plain uncompressed stream (e.g. after Android aapt2 strips .gz from assets)
    val plainOut = ModelManager.openMaybeGzip(java.io.ByteArrayInputStream(payload)).use { it.readBytes() }
    assertEquals(String(payload, Charsets.UTF_8), String(plainOut, Charsets.UTF_8))

    // 2. Gzipped stream (e.g. direct download from Hugging Face)
    val gzBuf = java.io.ByteArrayOutputStream()
    java.util.zip.GZIPOutputStream(gzBuf).use { it.write(payload) }
    val gzOut = ModelManager.openMaybeGzip(java.io.ByteArrayInputStream(gzBuf.toByteArray())).use { it.readBytes() }
    assertEquals(String(payload, Charsets.UTF_8), String(gzOut, Charsets.UTF_8))
  }

  @Test
  fun midDictationLanguageSwitchPreservesPreSwitchWordsOnReplace() {
    val assembler = TranscriptAssembler()

    // 1. User speaks English sentence and pauses
    val d1 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Hello","start":0.0,"end":0.3},{"text":"world.","start":0.3,"end":0.6}]},{"type":"eou","at":0.8,"p":0.95}]"""
    )
    assertEquals("Hello world.", d1.newlyCommittedText)

    // 2. The Spanish session starts after the English words, so all of them stay
    val cut = assembler.continueFrom(1.0)
    assertEquals("", cut.newlyCommittedText)
    assertEquals(null, cut.replacedAllCommittedText)

    // 3. New Spanish session commits and then emits `replace` from tinypar on finish
    val d2 = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Hola","start":0.0,"end":0.3},{"text":"mundo.","start":0.3,"end":0.6}]}]"""
    )
    assertEquals(" Hola mundo.", d2.newlyCommittedText)
    assertEquals("Hello world. Hola mundo.", d2.fullText)

    val d3 = assembler.applyEventsJson(
      """[{"type":"replace","words":[{"text":"¡Hola","start":0.0,"end":0.3},{"text":"mundo!","start":0.3,"end":0.6}]}]"""
    )
    assertEquals("Hello world. ¡Hola mundo!", d3.replacedAllCommittedText)
    assertEquals("Hello world. ¡Hola mundo!", d3.fullText)
  }

  @Test
  fun languageSwitchKeepsOpenWordsBeforeTheChangeAndDropsTheRest() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"See","start":0.0,"end":0.3}]},{"type":"partial","open":[{"text":"you","start":0.4,"end":0.6},{"text":"cull","start":1.2,"end":1.5}],"tail":[{"text":"soo","start":1.6,"end":1.9}]}]"""
    )
    val cut = assembler.continueFrom(1.1)
    assertEquals(" you", cut.newlyCommittedText)
    assertEquals(null, cut.replacedAllCommittedText)
    assertEquals("See you", cut.fullText)

    val next = assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"कल","start":0.1,"end":0.4}]}]""")
    assertEquals(" कल", next.newlyCommittedText)
    assertEquals("See you कल", next.fullText)
  }

  @Test
  fun languageSwitchRewritesFinalWordsThatWereInTheOtherLanguage() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Hello.","start":0.0,"end":0.5},{"text":"Cull","start":1.2,"end":1.5}]}]"""
    )
    val cut = assembler.continueFrom(1.1)
    assertEquals("Hello.", cut.replacedAllCommittedText)
    assertEquals("Hello.", cut.fullText)

    // A second switch still measures from the start of the dictation.
    assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"कल","start":0.1,"end":0.4},{"text":"see","start":2.0,"end":2.4}]}]""")
    assertEquals("Hello. कल", assembler.continueFrom(3.0).replacedAllCommittedText)
  }

  @Test
  fun boundaryOverlapDeduplicatesRepeatedWordAcrossLanguageSwitch() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"Good","start":0.0,"end":0.3},{"text":"morning","start":0.3,"end":0.7}]}]"""
    )
    assembler.continueFrom(0.8)
    val next = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"morning,","start":0.0,"end":0.2},{"text":"amigos.","start":0.3,"end":0.6}]}]"""
    )
    assertEquals(" amigos.", next.newlyCommittedText)
    assertEquals("Good morning amigos.", next.fullText)
  }

  @Test
  fun boundaryDuplicateStaysOutWhenTheFinalPassRewritesTheSession() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"Good","start":0.0,"end":0.3},{"text":"morning","start":0.3,"end":0.7}]}]""")
    assembler.continueFrom(0.8)
    val words = """[{"text":"morning,","start":0.0,"end":0.2},{"text":"amigos.","start":0.3,"end":0.6}]"""
    assembler.applyEventsJson("""[{"type":"commit","words":$words}]""")
    val rewritten = assembler.applyEventsJson("""[{"type":"replace","words":$words}]""")
    assertEquals("Good morning amigos.", rewritten.replacedAllCommittedText)
  }

  @Test
  fun wordsThatDifferOnlyInVowelSignsAreNotDuplicates() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"मेरी","start":0.0,"end":0.4}]}]""")
    assembler.continueFrom(0.5)
    val next = assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"मेरा","start":0.1,"end":0.4}]}]""")
    assertEquals("मेरी मेरा", next.fullText)
  }

  @Test
  fun externalPartialAndCommitSupportSherpaSimulatedStreaming() {
    val assembler = TranscriptAssembler()
    val p1 = assembler.setExternalPartialText("Hello")
    assertEquals("Hello", p1.currentPartialText)
    assertEquals("Hello", p1.fullText)

    val c1 = assembler.appendExternalText("Hello world.")
    assertEquals("Hello world.", c1.newlyCommittedText)
    assertEquals("", c1.currentPartialText)

    val p2 = assembler.setExternalPartialText("Next")
    assertEquals(" Next", p2.currentPartialText)
    assertEquals("Hello world. Next", p2.fullText)
  }

  private fun wordsJson(text: String) =
    text.split(' ').mapIndexed { i, w -> """{"text":"$w","start":$i.0,"end":$i.5}""" }.joinToString(",", "[", "]")

  private val seen = "the princess of the band but by the"

  @Test
  fun wordsOnTheScreenSurviveAnEmptyEnding() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"commit","words":${wordsJson("Hello there.")}}]""")
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson(seen)},"tail":[]}]""")
    val end = assembler.applyEventsJson("""[{"type":"partial","open":[],"tail":[]}]""", finished = true)
    assertEquals(" $seen", end.newlyCommittedText)
    assertEquals("Hello there. $seen", assembler.getFullText())
  }

  @Test
  fun wordsOnTheScreenSurviveWhenMostOfTheSentenceIsLost() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson(seen)},"tail":[]}]""")
    val end = assembler.applyEventsJson(
      """[{"type":"commit","words":${wordsJson("the princess.")}},{"type":"partial","open":[],"tail":[]}]"""
    )
    assertEquals(seen, end.newlyCommittedText)
    assertEquals(seen, assembler.getFullText())
  }

  @Test
  fun aBetterEndingReplacesTheWordsOnTheScreen() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson(seen)},"tail":[]}]""")
    val better = "the princess of a band bought it."
    val end = assembler.applyEventsJson("""[{"type":"commit","words":${wordsJson(better)}}]""", finished = true)
    assertEquals(better, end.newlyCommittedText)
  }

  @Test
  fun aShortNoiseCanStillBeTakenBack() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson("oh yes")},"tail":[]}]""")
    assembler.applyEventsJson("""[{"type":"partial","open":[],"tail":[]}]""", finished = true)
    assertEquals("", assembler.getFullText())
  }

  @Test
  fun aSentenceThatIsStillOpenMayChangeFreely() {
    val assembler = TranscriptAssembler()
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson(seen)},"tail":[]}]""")
    assembler.applyEventsJson("""[{"type":"partial","open":[],"tail":[]}]""")
    assembler.applyEventsJson("""[{"type":"partial","open":${wordsJson(seen)},"tail":[]}]""")
    assertEquals(seen, assembler.getFullText())
  }

  @Test
  fun hinglishOnlyChangesTheWordsOfItsOwnSession() {
    val assembler = TranscriptAssembler()
    assembler.hinglish = true
    val live = assembler.applyEventsJson(
      """[{"type":"partial","open":[{"text":"कल","start":0.1,"end":0.4}],"tail":[{"text":"की","start":0.4,"end":0.6}]}]"""
    )
    assertEquals("kal ki", live.currentPartialText)
    val done = assembler.applyEventsJson(
      """[{"type":"commit","words":[{"text":"कल","start":0.1,"end":0.4},{"text":"की","start":0.4,"end":0.6},{"text":"meeting।","start":0.6,"end":1.0}]}]"""
    )
    assertEquals("kal ki meeting.", done.newlyCommittedText)

    assembler.continueFrom(2.0)
    assembler.hinglish = false
    assembler.applyEventsJson("""[{"type":"commit","words":[{"text":"मराठी","start":0.1,"end":0.4}]}]""")
    assertEquals("kal ki meeting. मराठी", assembler.getFullText())

    assembler.reset()
    assertFalse(assembler.hinglish)
  }
}
