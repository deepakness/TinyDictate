package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class CustomWordCorrectorTest {
  @Test
  fun correctsCasingTyposSplitsAndMultiWordTerms() {
    val words = "Priya, Kubernetes, Bengaluru, Open Source"
    assertEquals(
      "Hi Priya, deploy Kubernetes in Bengaluru!",
      CustomWordCorrector.apply("Hi priya, deploy kubernetis in bengalooru!", words)
    )
    assertEquals(
      "We run Kubernetes daily.",
      CustomWordCorrector.apply("We run kuber netes daily.", words)
    )
    assertEquals(
      "This is Open Source software.",
      CustomWordCorrector.apply("This is open sorce software.", words)
    )
  }

  @Test
  fun doesNotCorruptUnrelatedOrShortCommonWords() {
    val words = "Priya, Goa, Rust"
    assertEquals(
      "The price was good in the past.",
      CustomWordCorrector.apply("The price was good in the past.", words)
    )
    assertEquals(
      "Go fast to the bus.",
      CustomWordCorrector.apply("Go fast to the bus.", words)
    )
  }

  @Test
  fun preservesIndicVowelMatrasAndCombiningMarks() {
    val words = "दीपक, बेंगलुरु"
    assertEquals(
      "नमस्ते दीपा और दीपक, बेंगलुरु में मिलते हैं।",
      CustomWordCorrector.apply("नमस्ते दीपा और दीपक, बेंगलुरु में मिलते हैं।", words)
    )
  }
}
