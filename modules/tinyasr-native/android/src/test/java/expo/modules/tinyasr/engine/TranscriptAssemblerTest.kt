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

    // 2. Mid-dictation switch freezes prior English words before starting Spanish session
    assembler.freezeCommittedSegment()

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
}
