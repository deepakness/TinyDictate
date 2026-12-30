package expo.modules.tinyasr.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogNativeTest {
  @Test
  fun resolveAutoCandidatesRespectsPreferredSubsetOfSharedPacks() {
    val installed = listOf("en-ru-uk.tzf", "hi-mr-ur.tzf")
    val preferred = listOf("en-ru-uk.tzf:en", "hi-mr-ur.tzf:hi")

    val candidates = ModelCatalogNative.resolveAutoCandidates(installed, preferred)
    assertEquals(listOf("en", "hi"), candidates.map { it.code })
    assertEquals(listOf("en-ru-uk.tzf", "hi-mr-ur.tzf"), candidates.map { it.packFile })
  }

  @Test
  fun resolveAutoCandidatesDefaultsUncoveredPacksToPrimaryLanguageOnly() {
    val installed = listOf("en-ru-uk.tzf", "hi-mr-ur.tzf", "fr-de.tzf")
    val preferred = emptyList<String>()

    val candidates = ModelCatalogNative.resolveAutoCandidates(installed, preferred)
    // Primary language of each pack only -> avoids Hindi/Urdu conflict out of the box
    assertEquals(listOf("en", "hi", "fr"), candidates.map { it.code })
  }

  @Test
  fun resolveAutoCandidatesSkipsUninstalledPreferredEntries() {
    val installed = listOf("hi-mr-ur.tzf")
    val preferred = listOf("en-ru-uk.tzf:en", "hi-mr-ur.tzf:hi")

    val candidates = ModelCatalogNative.resolveAutoCandidates(installed, preferred)
    assertEquals(listOf("hi"), candidates.map { it.code })
  }

  @Test
  fun buildMirrorUrlsProvidesThreeMirrorsForTinyLidAndTwoForLargePacks() {
    val lidUrls = ModelManager.buildMirrorUrls(
      fileName = ModelManager.LID_FILE,
      expectedCompressedBytes = 3_878_012L
    )
    assertEquals(3, lidUrls.size)
    assertTrue(lidUrls[0].startsWith(ModelManager.GITHUB_RAW_BASE_URL))
    assertTrue(lidUrls[1].startsWith(ModelManager.HF_BASE_URL))
    assertTrue(lidUrls[2].startsWith(ModelManager.JSDELIVR_BASE_URL))

    val largePackUrls = ModelManager.buildMirrorUrls(
      fileName = "en-ru-uk.tzf",
      expectedCompressedBytes = 33_400_935L
    )
    assertEquals(2, largePackUrls.size)
    assertTrue(largePackUrls[0].startsWith(ModelManager.GITHUB_RAW_BASE_URL))
    assertTrue(largePackUrls[1].startsWith(ModelManager.HF_BASE_URL))
    assertFalse(largePackUrls.any { it.startsWith(ModelManager.JSDELIVR_BASE_URL) })
  }

  @Test
  fun buildMirrorUrlsPrioritizesStickyWorkingMirror() {
    val urls = ModelManager.buildMirrorUrls(
      fileName = ModelManager.LID_FILE,
      expectedCompressedBytes = 3_878_012L,
      stickyBaseUrl = ModelManager.HF_BASE_URL
    )
    assertTrue(urls[0].startsWith(ModelManager.HF_BASE_URL))
    assertEquals(3, urls.distinct().size)
  }
}
