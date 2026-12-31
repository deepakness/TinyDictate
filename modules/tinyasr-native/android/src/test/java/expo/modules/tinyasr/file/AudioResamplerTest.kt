package expo.modules.tinyasr.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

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

    var totalOut = 0
    for (c in 0 until 10) {
      val out = resampler.processPcm16(bytes)
      totalOut += out.size
      for (s in out) {
        assertEquals(0.5f, s, 0.002f)
      }
    }

    assertEquals(16_000, totalOut)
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
    assertEquals(0.25f, out[out.size / 2], 0.001f)
  }
}
