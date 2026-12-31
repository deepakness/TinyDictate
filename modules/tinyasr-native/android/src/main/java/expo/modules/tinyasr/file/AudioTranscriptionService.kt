package expo.modules.tinyasr.file

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Foreground service that keeps long offline audio file transcriptions alive when the user
 * switches apps or locks the screen, displaying live progress and a Cancel action.
 */
class AudioTranscriptionService : Service() {
  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    ensureChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_CANCEL -> {
        FileTranscriber.getInstance(applicationContext).cancel()
        stopSelf(startId)
        return START_NOT_STICKY
      }
      ACTION_STOP -> {
        stopForegroundCompat()
        // Only if nothing newer is waiting: a file that starts again right after this one would
        // otherwise be stopped before it could show its notification, which crashes the app.
        stopSelf(startId)
        return START_NOT_STICKY
      }
      else -> {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Transcribing audio…"
        val detail = intent?.getStringExtra(EXTRA_DETAIL) ?: "Working offline on this phone"
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
        val notification = buildNotification(title, detail, progress)
        try {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
              NOTIFICATION_ID,
              notification,
              ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
          } else {
            startForeground(NOTIFICATION_ID, notification)
          }
        } catch (t: Throwable) {
          Log.w(TAG, "Could not elevate to foreground service: ${t.message}")
        }
        return START_NOT_STICKY
      }
    }
  }

  override fun onTimeout(startId: Int) {
    handleSystemTimeout()
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    handleSystemTimeout()
  }

  private fun handleSystemTimeout() {
    Log.w(TAG, "Foreground service time limit reached; cancelling cleanly and preserving partial transcript")
    FileTranscriber.getInstance(applicationContext).cancel()
    stopForegroundCompat()
    stopSelf()
  }

  private fun stopForegroundCompat() {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        stopForeground(STOP_FOREGROUND_REMOVE)
      } else {
        @Suppress("DEPRECATION")
        stopForeground(true)
      }
    } catch (_: Throwable) {
    }
  }

  private fun ensureChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val channel = NotificationChannel(
        CHANNEL_ID,
        "Audio transcription",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        description = "Progress while transcribing audio files offline"
        setShowBadge(false)
      }
      nm.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(title: String, detail: String, progressPercent: Int): Notification {
    val cancelIntent = Intent(this, AudioTranscriptionService::class.java).apply {
      action = ACTION_CANCEL
    }
    val cancelPending = PendingIntent.getService(
      this,
      1,
      cancelIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    val contentPending = openAppIntent(this, "transcribing", requestCode = 0)

    val builder = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_btn_speak_now)
      .setContentTitle(title)
      .setContentText(detail)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(0, "Cancel", cancelPending)
      .setContentIntent(contentPending)

    if (progressPercent in 0..100) {
      builder.setProgress(100, progressPercent, false)
    } else {
      builder.setProgress(0, 0, true)
    }
    return builder.build()
  }

  companion object {
    private const val TAG = "AudioTranscribeSvc"
    private const val CHANNEL_ID = "tinydictate_file_transcription"
    private const val NOTIFICATION_ID = 4201
    private const val FINISHED_CHANNEL_ID = "tinydictate_transcripts"
    private const val FINISHED_NOTIFICATION_ID = 4202
    const val ACTION_START = "expo.modules.tinyasr.file.START"
    const val ACTION_UPDATE = "expo.modules.tinyasr.file.UPDATE"
    const val ACTION_STOP = "expo.modules.tinyasr.file.STOP"
    const val ACTION_CANCEL = "expo.modules.tinyasr.file.CANCEL"
    const val EXTRA_TITLE = "title"
    const val EXTRA_DETAIL = "detail"
    const val EXTRA_PROGRESS = "progress"

    fun startOrUpdate(context: Context, title: String, detail: String, progressPercent: Int) {
      try {
        val intent = Intent(context, AudioTranscriptionService::class.java).apply {
          action = ACTION_UPDATE
          putExtra(EXTRA_TITLE, title)
          putExtra(EXTRA_DETAIL, detail)
          putExtra(EXTRA_PROGRESS, progressPercent)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          context.startForegroundService(intent)
        } else {
          context.startService(intent)
        }
      } catch (t: Throwable) {
        Log.w(TAG, "Foreground notification skipped: ${t.message}")
      }
    }

    /** [transcriptId] is null when nothing was saved, for example because the file has no speech. */
    fun notifyFinished(context: Context, fileName: String, transcriptId: String?, failed: Boolean) {
      try {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          manager.createNotificationChannel(
            NotificationChannel(
              FINISHED_CHANNEL_ID,
              "Finished transcripts",
              NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Tells you when an audio file has been transcribed" }
          )
        }
        val title = when {
          failed -> "Could not finish transcribing"
          transcriptId == null -> "No speech found"
          else -> "Transcript ready"
        }
        val route = when {
          transcriptId != null -> "transcript?id=$transcriptId"
          else -> "transcribing"
        }
        manager.notify(
          FINISHED_NOTIFICATION_ID,
          NotificationCompat.Builder(context, FINISHED_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(fileName)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context, route, requestCode = 2))
            .build()
        )
      } catch (t: Throwable) {
        Log.w(TAG, "Could not show the finished notification: ${t.message}")
      }
    }

    private fun openAppIntent(context: Context, route: String, requestCode: Int): PendingIntent =
      PendingIntent.getActivity(
        context,
        requestCode,
        Intent(Intent.ACTION_VIEW, Uri.parse("tinydictate:///$route")).apply {
          setPackage(context.packageName)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )

    fun stop(context: Context) {
      try {
        val intent = Intent(context, AudioTranscriptionService::class.java).apply {
          action = ACTION_STOP
        }
        context.startService(intent)
      } catch (_: Throwable) {
      }
    }
  }
}
