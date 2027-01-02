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
  fun resolveAutoCandidatesDoesNotListEnglishTwiceWhileBothModelsAreThere() {
    val installed = listOf("en-ru-uk.tzf", "en.tzf")
    assertEquals(
      listOf("en-ru-uk.tzf"),
      ModelCatalogNative.resolveAutoCandidates(installed, listOf("en-ru-uk.tzf:en")).map { it.packFile }
    )
    assertEquals(listOf("en.tzf"), ModelCatalogNative.resolveAutoCandidates(installed, emptyList()).map { it.packFile })
    val moved = ModelCatalogNative.resolveAutoCandidates(installed, listOf("en.tzf:en", "en-ru-uk.tzf:ru"))
    assertEquals(listOf("en", "ru"), moved.map { it.code })
  }

  @Test
  fun modelLanguagesKeepTheCodesOfTheCatalog() {
    val english = listOf("en-US", "en-CA", "en-GB", "en-AU")
    for (requested in listOf("en", "en-US", "en-GB", "en-IN", "auto")) {
      assertEquals("en", ModelCatalogNative.resolveModelLanguage("en.tzf", english, requested))
    }
    val arabic = listOf("ar", "ar-EG", "ar-Levantine")
    assertEquals("ar-EG", ModelCatalogNative.resolveModelLanguage("ar.tzf", arabic, "ar-EG"))
    assertEquals("ar", ModelCatalogNative.resolveModelLanguage("ar.tzf", arabic, "ar"))
    val chinese = listOf("zh-Hans", "zh-Hant")
    assertEquals("zh-Hans", ModelCatalogNative.resolveModelLanguage("zh.tzf", chinese, "zh"))
    val serbian = listOf("bg", "sr", "sr_latn")
    assertEquals("sr_latn", ModelCatalogNative.resolveModelLanguage("bg-sr-hr-bs-sl-mk.tzf", serbian, "sr_latn"))
    assertEquals("ru", ModelCatalogNative.resolveModelLanguage("en-ru-uk.tzf", listOf("en", "ru", "uk"), "ru"))
    assertEquals(null, ModelCatalogNative.resolveModelLanguage("en.tzf", emptyList(), "en"))
  }

  @Test
  fun modelsAreOutdatedOnlyWhenTheirChecksumIsNotTheLatest() {
    val latest = ModelFiles.sha256("en.tzf")!!
    assertFalse(ModelFiles.isOutdated("en.tzf", latest))
    assertTrue(ModelFiles.isOutdated("en.tzf", "0".repeat(64)))
    // Downloaded by 1.4.3, which did not keep checksums. None of those models has changed since.
    assertFalse(ModelFiles.isOutdated("hi-mr-ur.tzf", null))
    assertFalse(ModelFiles.isOutdated("something-else.tzf", "0".repeat(64)))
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

  @Test
  fun sherpaSupportsRequestRespectsModelLanguages() {
    val moonshineEn = SherpaCatalogNative.find("moonshine-base-en")!!
    assertTrue(SherpaCatalogNative.supportsRequest(moonshineEn, "en", listOf("en", "hi")))
    assertFalse(SherpaCatalogNative.supportsRequest(moonshineEn, "hi", listOf("en", "hi")))
    assertFalse(SherpaCatalogNative.supportsRequest(moonshineEn, "auto", listOf("en", "hi")))
    assertTrue(SherpaCatalogNative.supportsRequest(moonshineEn, "auto", listOf("en")))

    val parakeet = SherpaCatalogNative.find("parakeet-tdt-v3")!!
    assertTrue(SherpaCatalogNative.supportsRequest(parakeet, "de", listOf("en", "de")))
    assertFalse(SherpaCatalogNative.supportsRequest(parakeet, "hi", listOf("en", "hi")))
    assertTrue(SherpaCatalogNative.supportsRequest(parakeet, "auto", listOf("en", "fr")))
    assertFalse(SherpaCatalogNative.supportsRequest(parakeet, "auto", listOf("hi", "ta")))

    val whisper = SherpaCatalogNative.find("whisper-small")!!
    assertTrue(SherpaCatalogNative.supportsRequest(whisper, "hi", listOf("hi")))
    assertTrue(SherpaCatalogNative.supportsRequest(whisper, "auto", listOf("hi", "en")))
    // Languages absent from Whisper v2 must return false so Sherpa-ONNX never calls _Exit(-1)
    assertFalse(SherpaCatalogNative.supportsRequest(whisper, "ky", listOf("ky")))
    assertFalse(SherpaCatalogNative.supportsRequest(whisper, "or", listOf("or")))
    assertFalse(SherpaCatalogNative.supportsRequest(whisper, "ku-Kurmanji", listOf("ku-Kurmanji")))
    assertFalse(SherpaCatalogNative.supportsRequest(whisper, "yue", listOf("yue")))

    val whisperTurbo = SherpaCatalogNative.find("whisper-turbo")!!
    assertTrue(SherpaCatalogNative.supportsRequest(whisperTurbo, "yue", listOf("yue")))
    assertFalse(SherpaCatalogNative.supportsRequest(whisperTurbo, "ky", listOf("ky")))
  }
}
