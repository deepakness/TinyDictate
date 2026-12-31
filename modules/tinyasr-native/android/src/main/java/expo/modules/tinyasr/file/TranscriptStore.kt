package expo.modules.tinyasr.file

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the list of finished files shows. The text itself is only read when one is opened. */
data class TranscriptInfo(
  val id: String,
  val fileName: String,
  val createdAt: Long,
  val durationSeconds: Double,
  /** The language with the most text first. */
  val languages: List<String>,
  val engineUsed: String,
  /** False when the file was cancelled or failed part of the way through. */
  val complete: Boolean
)

/**
 * Keeps every transcript in the app's private storage until the user deletes it. The text and the
 * details are separate files so a long list opens without reading hours of text.
 */
class TranscriptStore(private val dir: File) {
  fun save(info: TranscriptInfo, segments: List<FileTranscriptSegment>) {
    val body = JSONArray()
    for (s in segments) {
      body.put(
        JSONObject()
          .put("start", s.start)
          .put("end", s.end)
          .put("text", s.text)
          .put("language", s.language)
      )
    }
    val meta = JSONObject()
      .put("id", info.id)
      .put("fileName", info.fileName)
      .put("createdAt", info.createdAt)
      .put("durationSeconds", info.durationSeconds)
      .put("languages", JSONArray(info.languages))
      .put("engineUsed", info.engineUsed)
      .put("complete", info.complete)
    dir.mkdirs()
    // The details go last: a transcript is listed only once its text is safely written.
    write(textFile(info.id), body.toString())
    write(infoFile(info.id), meta.toString())
  }

  /** Newest first. A damaged entry is skipped so it cannot hide the others. */
  fun list(): List<TranscriptInfo> =
    (dir.listFiles() ?: emptyArray())
      .filter { it.name.endsWith(INFO_SUFFIX) }
      .mapNotNull { readInfo(it) }
      .sortedByDescending { it.createdAt }

  fun find(id: String): TranscriptInfo? = if (isValidId(id)) readInfo(infoFile(id)) else null

  fun segments(id: String): List<FileTranscriptSegment> {
    if (!isValidId(id)) return emptyList()
    val body = JSONArray(textFile(id).readText())
    return (0 until body.length()).map { i ->
      val s = body.getJSONObject(i)
      FileTranscriptSegment(
        s.getDouble("start"),
        s.getDouble("end"),
        s.getString("text"),
        s.optString("language")
      )
    }
  }

  fun delete(id: String): Boolean {
    if (!isValidId(id)) return false
    val removed = infoFile(id).delete()
    textFile(id).delete()
    return removed
  }

  private fun readInfo(file: File): TranscriptInfo? = try {
    val meta = JSONObject(file.readText())
    val languages = meta.optJSONArray("languages") ?: JSONArray()
    TranscriptInfo(
      id = meta.getString("id"),
      fileName = meta.getString("fileName"),
      createdAt = meta.getLong("createdAt"),
      durationSeconds = meta.getDouble("durationSeconds"),
      languages = (0 until languages.length()).map { languages.getString(it) },
      engineUsed = meta.optString("engineUsed"),
      complete = meta.optBoolean("complete", true)
    )
  } catch (_: Exception) {
    null
  }

  private fun write(file: File, content: String) {
    val temp = File(dir, "${file.name}.tmp")
    temp.writeText(content)
    if (!temp.renameTo(file)) {
      temp.delete()
      throw java.io.IOException("Could not save ${file.name}")
    }
  }

  // Ids can arrive through a link, so they must never be able to point outside the folder.
  private fun isValidId(id: String): Boolean = id.isNotEmpty() && id.all { it.isDigit() }

  private fun infoFile(id: String) = File(dir, id + INFO_SUFFIX)

  private fun textFile(id: String) = File(dir, "$id.text.json")

  companion object {
    private const val INFO_SUFFIX = ".info.json"

    /** Languages by how much was said in each, the most first. */
    fun languagesOf(segments: List<FileTranscriptSegment>): List<String> =
      segments.filter { it.language.isNotBlank() }
        .groupBy { it.language }
        .mapValues { (_, spoken) -> spoken.sumOf { it.text.length } }
        .entries.sortedByDescending { it.value }
        .map { it.key }
  }
}
