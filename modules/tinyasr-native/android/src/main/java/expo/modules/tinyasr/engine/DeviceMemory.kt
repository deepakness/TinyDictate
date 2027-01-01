package expo.modules.tinyasr.engine

/** The memory size a phone is sold with. Android reports less, because the system keeps a part. */
internal object DeviceMemory {
  private const val GB = 1024L * 1024L * 1024L
  private val SIZES = listOf(1, 2, 3, 4, 6, 8, 10, 12, 16, 18, 24, 32)

  fun gigabytes(reportedBytes: Long): Int =
    SIZES.firstOrNull { reportedBytes <= it * GB } ?: (reportedBytes / GB).toInt()
}
