package expo.modules.tinyasr.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class AudioResamplerTest {
  @Test
  fun downmixesAndResamples48kStereoTo16kMonoAcrossChunks() {
    val resampler = AudioResampler(sourceSampleRate = 48_000, channelCount = 2, targetSampleRate = 16_000)

    // 1 second of 48kHz stereo PCM16 fed in 10 chunks of 4800 frames each
    val chunkFrames = 4_800
    val rawChunk = ByteBuffer.allocate(chunkFrames * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until chunkFrames) {
      rawChunk.putShort(16_384) // L = +0.5
      rawChunk.putShort(16_384) // R = +0.5
    }
    val bytes = rawChunk.array()

    val collected = ArrayList<Float>(16_000)
    for (c in 0 until 10) {
      val out = resampler.processPcm16(bytes)
      for (s in out) collected.add(s)
    }

    assertEquals(16_000, collected.size)
    // Skip initial ~40-sample Butterworth filter settling transient, then verify unity DC gain
    for (i in 40 until collected.size) {
      assertEquals(0.5f, collected[i], 0.005f)
    }
  }

  @Test
  fun passthrough16kMonoPreservesSamples() {
    val resampler = AudioResampler(sourceSampleRate = 16_000, channelCount = 1, targetSampleRate = 16_000)
    val raw = ByteBuffer.allocate(4 * 2).order(ByteOrder.LITTLE_ENDIAN)
    raw.putShort(0)
    raw.putShort(16_384)
    raw.putShort(-16_384)
    raw.putShort(32_767)
    val out = resampler.processPcm16(raw.array())
    assertEquals(4, out.size)
    assertEquals(0f, out[0], 0.001f)
    assertEquals(0.5f, out[1], 0.001f)
    assertEquals(-0.5f, out[2], 0.001f)
    assertTrue(out[3] > 0.99f)
  }

  @Test
  fun resamples44100To16000WithAccurateLength() {
    val resampler = AudioResampler(sourceSampleRate = 44_100, channelCount = 1, targetSampleRate = 16_000)
    val oneSec = FloatArray(44_100) { 0.25f }
    val out = resampler.processMonoFloat(oneSec)
    assertTrue("Expected ~16000 samples, got ${out.size}", out.size in 15_995..16_005)
    assertEquals(0.25f, out[out.size / 2], 0.005f)
  }

  @Test
  fun lowPassFilterRejectsAliasingHighFrequencyToneAndPreservesSpeechBand() {
    // 10 kHz tone in a 48 kHz recording would fold down to 6 kHz without anti-aliasing
    val highResampler = AudioResampler(sourceSampleRate = 48_000, channelCount = 1, targetSampleRate = 16_000)
    val highTone = FloatArray(48_000) { i -> sin(2.0 * PI * 10_000.0 * i / 48_000.0).toFloat() }
    val highOut = highResampler.processMonoFloat(highTone)
    val highRms = rms(highOut, start = 200)
    assertTrue("Expected 10 kHz tone to be strongly attenuated (<0.08 RMS), got $highRms", highRms < 0.08)

    // 1 kHz speech-band tone should pass through near full amplitude (~0.707 RMS)
    val speechResampler = AudioResampler(sourceSampleRate = 48_000, channelCount = 1, targetSampleRate = 16_000)
    val speechTone = FloatArray(48_000) { i -> sin(2.0 * PI * 1_000.0 * i / 48_000.0).toFloat() }
    val speechOut = speechResampler.processMonoFloat(speechTone)
    val speechRms = rms(speechOut, start = 200)
    assertTrue("Expected 1 kHz speech tone to pass cleanly (>0.65 RMS), got $speechRms", speechRms > 0.65)
  }

  private fun rms(samples: FloatArray, start: Int): Double {
    var sum = 0.0
    val count = samples.size - start
    for (i in start until samples.size) {
      val v = samples[i].toDouble()
      sum += v * v
    }
    return sqrt(sum / count.coerceAtLeast(1))
  }
}
