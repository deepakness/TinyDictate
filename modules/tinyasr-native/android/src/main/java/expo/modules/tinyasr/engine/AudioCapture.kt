package expo.modules.tinyasr.engine

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Captures 16 kHz mono PCM16 audio from Android's microphone on a dedicated high-priority thread,
 * converts it to normalized [-1, 1] floats in ~100 ms chunks, and reports RMS audio levels.
 */
class AudioCapture(
  private val onChunk: (pcm: FloatArray, rmsLevel: Float) -> Unit,
  private val onError: (String) -> Unit
) {
  private val running = AtomicBoolean(false)
  private var thread: Thread? = null

  fun isRunning(): Boolean = running.get()

  @SuppressLint("MissingPermission")
  fun start() {
    if (!running.compareAndSet(false, true)) return

    val minBuf = AudioRecord.getMinBufferSize(
      SAMPLE_RATE,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    if (minBuf <= 0) {
      running.set(false)
      onError("AudioRecord is not supported on this device (minBuf=$minBuf)")
      return
    }

    val bufferBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 2 * 4)
    val recorder = try {
      AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferBytes
      )
    } catch (se: SecurityException) {
      running.set(false)
      onError("Microphone permission is required for dictation.")
      return
    } catch (t: Throwable) {
      running.set(false)
      onError("Could not initialize microphone: ${t.message}")
      return
    }

    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
      recorder.release()
      running.set(false)
      onError("Microphone failed to initialize (possibly busy in another app).")
      return
    }

    val worker = Thread({
      Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
      val shortBuf = ShortArray(CHUNK_SAMPLES)
      try {
        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
          onError("Microphone could not start recording.")
          return@Thread
        }

        while (running.get()) {
          val read = recorder.read(shortBuf, 0, shortBuf.size)
          if (read > 0) {
            val floats = FloatArray(read)
            var sumSq = 0.0
            for (i in 0 until read) {
              val v = shortBuf[i] / 32768.0f
              floats[i] = v
              sumSq += (v * v).toDouble()
            }
            val rms = sqrt(sumSq / read).toFloat()
            val normalizedLevel = (rms * 5.0f).coerceIn(0f, 1f)
            onChunk(floats, normalizedLevel)
          } else if (read < 0) {
            Log.w(TAG, "AudioRecord.read returned error $read")
            if (read == AudioRecord.ERROR_DEAD_OBJECT || read == AudioRecord.ERROR_INVALID_OPERATION) {
              onError("Microphone stream interrupted (code $read).")
              break
            }
          }
        }
      } catch (t: Throwable) {
        if (running.get()) {
          Log.e(TAG, "Audio capture loop error", t)
          onError("Audio capture failed: ${t.message}")
        }
      } finally {
        running.set(false)
        try {
          if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
            recorder.stop()
          }
        } catch (_: Throwable) {
        }
        try {
          recorder.release()
        } catch (_: Throwable) {
        }
      }
    }, "TinyAsrAudioCapture")

    thread = worker
    worker.start()
  }

  fun stop() {
    running.set(false)
    val t = thread
    thread = null
    if (t != null && t !== Thread.currentThread()) {
      try {
        t.join(500)
      } catch (_: InterruptedException) {
      }
    }
  }

  companion object {
    private const val TAG = "AudioCapture"
    const val SAMPLE_RATE = 16000
    const val CHUNK_SAMPLES = 1600 // 100 ms at 16 kHz
  }
}
