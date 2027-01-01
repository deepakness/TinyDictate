package expo.modules.tinyasr.file

import expo.modules.tinyasr.engine.LanguageChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class PieceBuilderTest {
  private val en = LanguageChoice("en-ru-uk.tzf", "en", "English")
  private val hi = LanguageChoice("hi-mr-ur.tzf", "hi", "Hindi")

  /** Lengths and languages of the pieces made from spans of [seconds]. */
  private fun pieces(
    spans: List<Pair<LanguageChoice, Int>>,
    target: Double,
    shortPieces: Int = 0,
    pauses: Boolean = true
  ): List<Pair<String, Int>> {
    val builder = PieceBuilder(target, shortPieces)
    var at = 0L
    val out = spans.flatMap { (choice, seconds) ->
      val audio = AudioSpan(at, FloatArray(seconds * 16_000), pauses)
      at = audio.endSample
      builder.add(SpokenSpan(audio, choice))
    } + listOfNotNull(builder.take())
    assertEquals(0L, out.first().startSample)
    out.zipWithNext { a, b -> assertEquals(a.endSample, b.startSample) }
    assertEquals(at, out.last().endSample)
    return out.map { it.choice.code to ((it.endSample - it.startSample) / 16_000).toInt() }
  }

  @Test
  fun eachLanguageChangeStartsANewPiece() {
    assertEquals(
      listOf("en" to 10, "hi" to 5, "en" to 5),
      pieces(listOf(en to 5, en to 5, hi to 5, en to 5), target = 60.0)
    )
  }

  @Test
  fun theFirstPiecesAreShort() {
    assertEquals(
      listOf("en" to 30, "en" to 60, "en" to 30),
      pieces(List(24) { en to 5 }, target = 60.0, shortPieces = 1)
    )
  }

  @Test
  fun withoutPausesItStillEnds() {
    assertEquals(listOf("en" to 60, "en" to 15), pieces(List(15) { en to 5 }, target = 30.0, pauses = false))
  }

  @Test
  fun longRecordingsGetLongerPieces() {
    assertEquals(30.0, PieceBuilder.targetSeconds(120.0, 4), 0.0)
    assertEquals(50.0, PieceBuilder.targetSeconds(600.0, 4), 0.0)
    assertEquals(90.0, PieceBuilder.targetSeconds(7_200.0, 4), 0.0)
    assertEquals(90.0, PieceBuilder.targetSeconds(-1.0, 4), 0.0)
  }
}
