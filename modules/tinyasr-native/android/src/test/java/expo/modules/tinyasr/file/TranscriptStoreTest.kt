package expo.modules.tinyasr.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TranscriptStoreTest {
  @get:Rule
  val folder = TemporaryFolder()

  private val dir by lazy { File(folder.root, "transcripts") }
  private val store by lazy { TranscriptStore(dir) }
  private val segments = listOf(
    FileTranscriptSegment(0.0, 2.5, "Thanks for \"coming\".", "en"),
    FileTranscriptSegment(2.5, 6.0, "शुरू में सिर्फ़ किताबें थीं।", "hi")
  )

  private fun info(id: String, createdAt: Long, complete: Boolean = true) = TranscriptInfo(
    id, "Interview.m4a", createdAt, 6.0, listOf("hi", "en"), "tinyasr", complete
  )

  @Test
  fun `a saved transcript comes back unchanged`() {
    store.save(info("1", 10), segments)
    assertEquals(info("1", 10), store.find("1"))
    assertEquals(segments, store.segments("1"))
  }

  @Test
  fun `the newest is listed first and a damaged one is skipped`() {
    assertTrue(store.list().isEmpty())
    store.save(info("1", 10), segments)
    store.save(info("2", 20, complete = false), segments)
    File(dir, "3.info.json").writeText("{")
    assertEquals(listOf("2", "1"), store.list().map { it.id })
    assertFalse(store.list().first().complete)
  }

  @Test
  fun `deleting removes both files`() {
    store.save(info("1", 10), segments)
    assertTrue(store.delete("1"))
    assertNull(store.find("1"))
    assertEquals(0, dir.listFiles()!!.size)
  }

  @Test
  fun `an id cannot reach outside the folder`() {
    val outside = File(folder.root, "secret.info.json").apply { writeText("{}") }
    assertFalse(store.delete("../secret"))
    assertNull(store.find("../secret"))
    assertTrue(store.segments("../secret").isEmpty())
    assertTrue(outside.exists())
  }

  @Test
  fun `languages are ordered by how much was said`() {
    assertEquals(
      listOf("hi", "en"),
      TranscriptStore.languagesOf(
        listOf(
          FileTranscriptSegment(0.0, 1.0, "Hi.", "en"),
          FileTranscriptSegment(1.0, 2.0, "एक लंबा वाक्य।", "hi"),
          FileTranscriptSegment(2.0, 3.0, "…", "")
        )
      )
    )
  }
}
