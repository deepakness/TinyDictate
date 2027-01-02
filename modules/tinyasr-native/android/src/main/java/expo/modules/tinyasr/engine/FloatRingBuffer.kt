package expo.modules.tinyasr.engine

/**
 * Primitive [FloatArray]-backed FIFO queue that avoids `ArrayList<Float>` boxing and O(N) head
 * shifts in audio pipelines. Grows automatically if pushed beyond its initial capacity.
 */
internal class FloatRingBuffer(initialCapacity: Int = 4_096) {
  private var buf = FloatArray(initialCapacity.coerceAtLeast(64))
  private var head = 0
  private var count = 0

  val size: Int get() = count
  fun isEmpty(): Boolean = count == 0
  fun isNotEmpty(): Boolean = count > 0

  fun clear() {
    head = 0
    count = 0
  }

  fun push(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset) {
    if (length <= 0) return
    ensureCapacity(count + length)
    val tail = (head + count) % buf.size
    val first = minOf(length, buf.size - tail)
    System.arraycopy(samples, offset, buf, tail, first)
    val rest = length - first
    if (rest > 0) {
      System.arraycopy(samples, offset + first, buf, 0, rest)
    }
    count += length
  }

  /** Reads [length] samples into [dest] and removes them from the buffer. */
  fun pollInto(dest: FloatArray, length: Int = dest.size): Int {
    val n = minOf(length, count, dest.size)
    if (n <= 0) return 0
    val first = minOf(n, buf.size - head)
    System.arraycopy(buf, head, dest, 0, first)
    val rest = n - first
    if (rest > 0) {
      System.arraycopy(buf, 0, dest, first, rest)
    }
    head = (head + n) % buf.size
    count -= n
    return n
  }

  /** Copies all current samples into a new contiguous array without modifying the buffer. */
  fun toFloatArray(): FloatArray {
    val out = FloatArray(count)
    if (count == 0) return out
    val first = minOf(count, buf.size - head)
    System.arraycopy(buf, head, out, 0, first)
    val rest = count - first
    if (rest > 0) {
      System.arraycopy(buf, 0, out, first, rest)
    }
    return out
  }

  /** Keeps only the most recent [maxSamples] samples, dropping older audio from the front. */
  fun trimToLast(maxSamples: Int) {
    if (count <= maxSamples) return
    val drop = count - maxSamples.coerceAtLeast(0)
    head = (head + drop) % buf.size
    count -= drop
  }

  private fun ensureCapacity(needed: Int) {
    if (needed <= buf.size) return
    var nextCap = buf.size * 2
    while (nextCap < needed) nextCap *= 2
    val next = FloatArray(nextCap)
    if (count > 0) {
      val first = minOf(count, buf.size - head)
      System.arraycopy(buf, head, next, 0, first)
      val rest = count - first
      if (rest > 0) {
        System.arraycopy(buf, 0, next, first, rest)
      }
    }
    buf = next
    head = 0
  }
}
