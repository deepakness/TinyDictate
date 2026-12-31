package expo.modules.tinyasr.file

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streaming PCM converter that downmixes multi-channel 16-bit PCM to mono float in [-1, 1]
 * and resamples to 16 kHz with continuous linear interpolation across chunk boundaries.
 *
 * Pure Kotlin (no Android dependencies) so it can be unit-tested directly.
 */
class AudioResampler(
  private val sourceSampleRate: Int,
  private val channelCount: Int,
  private val targetSampleRate: Int = 16_000
) {
  init {
    require(sourceSampleRate > 0) { "sourceSampleRate must be > 0" }
    require(channelCount > 0) { "channelCount must be > 0" }
    require(targetSampleRate > 0) { "targetSampleRate must be > 0" }
  }

  private val step = sourceSampleRate.toDouble() / targetSampleRate.toDouble()
  private var lastMonoSample = 0f
  private var hasLastSample = false
  private var fractionalPos = 0.0

  fun processPcm16(bytes: ByteArray, length: Int = bytes.size): FloatArray {
    if (length <= 0) return FloatArray(0)
    val frameBytes = channelCount * 2
    val frameCount = length / frameBytes
    if (frameCount <= 0) return FloatArray(0)

    val bb = ByteBuffer.wrap(bytes, 0, frameCount * frameBytes).order(ByteOrder.LITTLE_ENDIAN)
    val mono = FloatArray(frameCount)
    val invChannels = 1f / channelCount.toFloat()
    for (i in 0 until frameCount) {
      var sum = 0f
      for (ch in 0 until channelCount) {
        sum += bb.short.toFloat() / 32768f
      }
      mono[i] = (sum * invChannels).coerceIn(-1f, 1f)
    }
    return processMonoFloat(mono)
  }

  fun processMonoFloat(mono: FloatArray): FloatArray {
    if (mono.isEmpty()) return FloatArray(0)
    if (sourceSampleRate == targetSampleRate) {
      lastMonoSample = mono[mono.size - 1]
      hasLastSample = true
      return mono
    }

    val estimated = ((mono.size / step) + 4).toInt().coerceAtLeast(1)
    val out = FloatArray(estimated)
    var outLen = 0

    var pos = fractionalPos
    while (pos < mono.size.toDouble()) {
      val idx = kotlin.math.floor(pos).toInt()
      val frac = (pos - idx).toFloat()
      val a = when {
        idx < 0 -> if (hasLastSample) lastMonoSample else mono[0]
        idx >= mono.size -> mono[mono.size - 1]
        else -> mono[idx]
      }
      val b = when {
        idx + 1 < 0 -> if (hasLastSample) lastMonoSample else mono[0]
        idx + 1 >= mono.size -> mono[mono.size - 1]
        else -> mono[idx + 1]
      }
      if (outLen >= out.size) {
        break
      }
      out[outLen++] = a + (b - a) * frac
      pos += step
    }

    fractionalPos = pos - mono.size.toDouble()
    lastMonoSample = mono[mono.size - 1]
    hasLastSample = true

    return if (outLen == out.size) out else out.copyOf(outLen)
  }
}
