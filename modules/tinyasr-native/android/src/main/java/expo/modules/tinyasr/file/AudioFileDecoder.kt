package expo.modules.tinyasr.file

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.FileNotFoundException
import java.io.IOException

data class AudioFileMetadata(
  val uri: String,
  val displayName: String,
  val sizeBytes: Long,
  val durationSeconds: Double,
  val mimeType: String
)

/**
 * Zero-bloat streaming audio decoder built on Android's native `MediaExtractor` + `MediaCodec`.
 *
 * Supports MP3, M4A/AAC, OGG/Opus (WhatsApp & Telegram voice notes), WAV, FLAC, AMR, 3GP, and
 * audio tracks inside MP4/MKV/WebM videos without bundling FFmpeg or buffering whole files in RAM.
 */
object AudioFileDecoder {
  private const val TAG = "AudioFileDecoder"
  private const val TARGET_SAMPLE_RATE = 16_000
  private const val CHUNK_SAMPLES = 16_000 // 1.0 second chunks
  private const val TIMEOUT_US = 15_000L
  private const val UNREADABLE = "This file could not be read. It may be damaged, or not be a recording."
  private const val NOT_FOUND = "This file could not be opened. It may have been moved or deleted."

  fun inspect(context: Context, uri: Uri): AudioFileMetadata {
    var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "audio"
    var sizeBytes = -1L
    try {
      context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (nameIdx >= 0) {
            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
          }
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
            sizeBytes = cursor.getLong(sizeIdx)
          }
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Failed reading OpenableColumns for $uri: ${t.message}")
    }

    val mimeType = context.contentResolver.getType(uri) ?: ""
    var durationSeconds = -1.0
    val extractor = MediaExtractor()
    try {
      setDataSource(context, extractor, uri)
      val trackIdx = findAudioTrack(extractor)
      if (trackIdx >= 0) {
        val format = extractor.getTrackFormat(trackIdx)
        if (format.containsKey(MediaFormat.KEY_DURATION)) {
          val us = format.getLong(MediaFormat.KEY_DURATION)
          if (us > 0L) durationSeconds = us / 1_000_000.0
        }
      }
    } catch (t: Throwable) {
      Log.w(TAG, "Failed probing duration for $uri: ${t.message}")
    } finally {
      try {
        extractor.release()
      } catch (_: Throwable) {
      }
    }

    return AudioFileMetadata(
      uri = uri.toString(),
      displayName = displayName,
      sizeBytes = sizeBytes,
      durationSeconds = durationSeconds,
      mimeType = mimeType
    )
  }

  /**
   * Streams decoded 16 kHz mono float PCM chunks to [onChunk] until EOF or [isCancelled] becomes true.
   * Returns total decoded audio duration in seconds.
   */
  fun decodeStreaming(
    context: Context,
    uri: Uri,
    isCancelled: () -> Boolean,
    onChunk: (pcm16k: FloatArray, decodedSeconds: Double) -> Unit
  ): Double {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      openForDecoding(context, extractor, uri)
      val trackIdx = findAudioTrack(extractor)
      if (trackIdx < 0) {
        throw IOException("There is no sound in this file.")
      }
      extractor.selectTrack(trackIdx)
      val format = extractor.getTrackFormat(trackIdx)
      val mime = format.getString(MediaFormat.KEY_MIME)
        ?: throw IOException(UNREADABLE)

      var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      var resampler = AudioResampler(sampleRate, channels, TARGET_SAMPLE_RATE)

      codec = openCodec(mime, format)

      val bufferInfo = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false
      var totalOutSamples = 0L

      val accumulator = FloatArray(CHUNK_SAMPLES)
      var accLen = 0
      var scratchBytes = ByteArray(16 * 1024)

      fun emitFloat(samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
          val take = minOf(samples.size - offset, CHUNK_SAMPLES - accLen)
          System.arraycopy(samples, offset, accumulator, accLen, take)
          accLen += take
          offset += take
          if (accLen == CHUNK_SAMPLES) {
            totalOutSamples += CHUNK_SAMPLES
            onChunk(accumulator.copyOf(), totalOutSamples.toDouble() / TARGET_SAMPLE_RATE)
            accLen = 0
          }
        }
      }

      while (!outputDone && !isCancelled()) {
        if (!inputDone) {
          val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
          if (inIdx >= 0) {
            val inBuf = codec.getInputBuffer(inIdx)
            val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
            if (sampleSize < 0) {
              codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              val pts = extractor.sampleTime.coerceAtLeast(0L)
              codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
              extractor.advance()
            }
          }
        }

        val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
        when {
          outIdx >= 0 -> {
            val outBuf = codec.getOutputBuffer(outIdx)
            if (outBuf != null && bufferInfo.size > 0) {
              outBuf.position(bufferInfo.offset)
              outBuf.limit(bufferInfo.offset + bufferInfo.size)
              if (scratchBytes.size < bufferInfo.size) {
                scratchBytes = ByteArray(bufferInfo.size)
              }
              outBuf.get(scratchBytes, 0, bufferInfo.size)
              val resampled = resampler.processPcm16(scratchBytes, bufferInfo.size)
              if (resampled.isNotEmpty()) {
                emitFloat(resampled)
              }
            }
            codec.releaseOutputBuffer(outIdx, false)
            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
              outputDone = true
            }
          }

          outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val outFmt = codec.outputFormat
            val newRate = if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
              outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
              sampleRate
            }
            val newCh = if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
              outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
              channels
            }
            if (newRate != sampleRate || newCh != channels) {
              sampleRate = newRate
              channels = newCh
              resampler = AudioResampler(sampleRate, channels, TARGET_SAMPLE_RATE)
            }
          }
        }
      }

      if (!isCancelled() && accLen > 0) {
        totalOutSamples += accLen
        onChunk(accumulator.copyOf(accLen), totalOutSamples.toDouble() / TARGET_SAMPLE_RATE)
      }

      return totalOutSamples.toDouble() / TARGET_SAMPLE_RATE
    } catch (e: MediaCodec.CodecException) {
      throw IOException(UNREADABLE, e)
    } finally {
      try {
        codec?.stop()
      } catch (_: Throwable) {
      }
      try {
        codec?.release()
      } catch (_: Throwable) {
      }
      try {
        extractor.release()
      } catch (_: Throwable) {
      }
    }
  }

  /** Android's own messages ("Failed to instantiate extractor.") mean nothing to most people. */
  private fun openForDecoding(context: Context, extractor: MediaExtractor, uri: Uri) {
    try {
      setDataSource(context, extractor, uri)
    } catch (e: SecurityException) {
      throw IOException(NOT_FOUND, e)
    } catch (e: FileNotFoundException) {
      throw IOException(NOT_FOUND, e)
    } catch (e: Exception) {
      throw IOException(UNREADABLE, e)
    }
  }

  private fun openCodec(mime: String, format: MediaFormat): MediaCodec {
    var codec: MediaCodec? = null
    try {
      codec = MediaCodec.createDecoderByType(mime)
      codec.configure(format, null, null, 0)
      codec.start()
      return codec
    } catch (e: Exception) {
      codec?.release()
      throw IOException("This phone cannot play this kind of audio, so it cannot be transcribed.", e)
    }
  }

  private fun setDataSource(context: Context, extractor: MediaExtractor, uri: Uri) {
    if (uri.scheme == "file" && uri.path != null) {
      extractor.setDataSource(uri.path!!)
    } else {
      context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
        extractor.setDataSource(pfd.fileDescriptor)
      } ?: throw IOException("Could not open audio file.")
    }
  }

  private fun findAudioTrack(extractor: MediaExtractor): Int {
    for (i in 0 until extractor.trackCount) {
      val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
      if (mime.startsWith("audio/")) return i
    }
    return -1
  }
}
