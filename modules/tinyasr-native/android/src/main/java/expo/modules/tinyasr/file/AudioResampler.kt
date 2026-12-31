package expo.modules.tinyasr.file

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Streaming PCM converter that downmixes multi-channel 16-bit PCM to mono float in [-1, 1],
 * applies a 6th-order Butterworth anti-aliasing low-pass filter when downsampling (cutoff ~6.4 kHz
 * for 16 kHz output so energy above 8 kHz Nyquist does not alias into speech), and resamples to
 * 16 kHz with continuous linear interpolation across chunk boundaries.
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

  private class BiquadLowPass(cutoffHz: Double, sampleRateHz: Double, q: Double) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var z1 = 0.0
    private var z2 = 0.0

    init {
      val w0 = 2.0 * PI * cutoffHz / sampleRateHz
      val cosW0 = cos(w0)
      val sinW0 = sin(w0)
      val alpha = sinW0 / (2.0 * q)
      val a0 = 1.0 + alpha
      b0 = ((1.0 - cosW0) * 0.5) / a0
      b1 = (1.0 - cosW0) / a0
      b2 = b0
      a1 = (-2.0 * cosW0) / a0
      a2 = (1.0 - alpha) / a0
    }

    fun process(x: Double): Double {
      val y = b0 * x + z1
      z1 = b1 * x - a1 * y + z2
      z2 = b2 * x - a2 * y
      return y
    }
  }

  private val step = sourceSampleRate.toDouble() / targetSampleRate.toDouble()
  private val lowPassStages: Array<BiquadLowPass>? = if (sourceSampleRate > targetSampleRate) {
    // 6th-order Butterworth low-pass at 0.40 * targetSampleRate (6.4 kHz for 16 kHz output)
    val cutoff = (targetSampleRate * 0.40).coerceAtMost(sourceSampleRate * 0.45)
    val fs = sourceSampleRate.toDouble()
    arrayOf(
      BiquadLowPass(cutoff, fs, 0.5176380902050415),
      BiquadLowPass(cutoff, fs, 0.7071067811865476),
      BiquadLowPass(cutoff, fs, 1.9318516525781366)
    )
  } else {
    null
  }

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

    val filtered = if (lowPassStages != null) {
      val outFiltered = FloatArray(mono.size)
      for (i in mono.indices) {
        var v = mono[i].toDouble()
        for (stage in lowPassStages) {
          v = stage.process(v)
        }
        outFiltered[i] = v.toFloat().coerceIn(-1f, 1f)
      }
      outFiltered
    } else {
      mono
    }

    val estimated = ((filtered.size / step) + 4).toInt().coerceAtLeast(1)
    val out = FloatArray(estimated)
    var outLen = 0

    var pos = fractionalPos
    while (pos < filtered.size.toDouble()) {
      val idx = kotlin.math.floor(pos).toInt()
      val frac = (pos - idx).toFloat()
      val a = when {
        idx < 0 -> if (hasLastSample) lastMonoSample else filtered[0]
        idx >= filtered.size -> filtered[filtered.size - 1]
        else -> filtered[idx]
      }
      val b = when {
        idx + 1 < 0 -> if (hasLastSample) lastMonoSample else filtered[0]
        idx + 1 >= filtered.size -> filtered[filtered.size - 1]
        else -> filtered[idx + 1]
      }
      if (outLen >= out.size) {
        break
      }
      out[outLen++] = a + (b - a) * frac
      pos += step
    }

    fractionalPos = pos - filtered.size.toDouble()
    lastMonoSample = filtered[filtered.size - 1]
    hasLastSample = true

    return if (outLen == out.size) out else out.copyOf(outLen)
  }
}
