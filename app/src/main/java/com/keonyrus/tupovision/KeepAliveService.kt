package com.keonyrus.tupovision

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the conversation alive with the screen off: a foreground service with a notification and a
 * partial wake lock. The work itself lives in [Engine].
 */
class KeepAliveService : Service() {

  companion object {
    private const val TAG = "TupoVision"
    private const val CHANNEL_ID = "conversation"
    private const val NOTIFICATION_ID = 1001
    private const val ACTION_STOP = "com.keonyrus.tupovision.STOP"
    private const val ACTION_LISTEN = "com.keonyrus.tupovision.LISTEN"
    private const val ACTION_STOP_TALKING = "com.keonyrus.tupovision.STOP_TALKING"
    private const val WAKELOCK_TAG = "TupoVision::Conversation"
    // Backstop for a leaked lock; the normal release is in releaseWakeLock().
    private const val WAKELOCK_TIMEOUT_MS = 3L * 60L * 60L * 1000L

    fun start(context: Context) {
      context.startForegroundService(Intent(context, KeepAliveService::class.java))
    }

    fun stop(context: Context) {
      // The service is already running here, so a plain start delivers the stop request to
      // onStartCommand without a new foreground promise.
      val intent = Intent(context, KeepAliveService::class.java).setAction(ACTION_STOP)
      try {
        context.startService(intent)
      } catch (e: Exception) {
        context.stopService(Intent(context, KeepAliveService::class.java))
      }
    }
  }

  private var wakeLock: PowerManager.WakeLock? = null
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private var watching = false

  /** What the notification says and offers depends on whether the conversation is on. */
  private data class Shown(
      val running: Boolean,
      val resting: Boolean,
      val standby: Boolean,
      val idleRest: Boolean,
      val tapStandby: Boolean,
  )

  private fun shown(): Shown =
      Engine.state.value.let { Shown(it.running, it.resting, it.standby, it.idleRest, it.tapStandby) }

  /** Rebuilds the notification whenever the conversation starts, stops, rests or settings change. */
  private fun watchState() {
    if (watching) return
    watching = true
    scope.launch {
      Engine.state
          .map { Shown(it.running, it.resting, it.standby, it.idleRest, it.tapStandby) }
          .distinctUntilChanged()
          .collect { current ->
            runCatching {
              getSystemService(NotificationManager::class.java)
                  .notify(NOTIFICATION_ID, buildNotification(current))
            }
          }
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    try {
      startForeground(NOTIFICATION_ID, buildNotification(shown()), serviceTypes())
    } catch (e: Exception) {
      Log.e(TAG, "Could not enter the foreground", e)
      stopSelf()
      return START_NOT_STICKY
    }
    watchState()
    if (intent?.action == ACTION_LISTEN) {
      Engine.resumeListening()
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_STOP_TALKING) {
      Engine.stop()
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_STOP) {
      releaseWakeLock()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }
    acquireWakeLock()
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    scope.cancel()
    releaseWakeLock()
    super.onDestroy()
  }

  /** The microphone type is only legal once the user has granted the microphone. */
  private fun serviceTypes(): Int {
    val micGranted =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
    if (micGranted) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    // MetaClaw: lets questions asked with the screen off still carry the phone's location.
    if (PhoneLocation.granted(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
    return types
  }

  private fun buildNotification(now: Shown): Notification {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, "Conversation", NotificationManager.IMPORTANCE_LOW).apply {
          setShowBadge(false)
        },
    )
    val open =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    fun action(code: Int, label: String, name: String) =
        Notification.Action.Builder(
                null,
                label,
                PendingIntent.getService(
                    this,
                    code,
                    Intent(this, KeepAliveService::class.java).setAction(name),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
    val (title, text) =
        when {
          now.running && now.idleRest ->
              "MetaClaw is listening" to "Say \"oye Claw\". Rests after 2 min without questions."
          now.running -> "MetaClaw is listening" to "Say \"oye Claw\"."
          now.resting -> "MetaClaw is resting" to "Hey Meta works. Listen brings Claw back."
          now.standby ->
              "MetaClaw standby" to
                  (if (now.tapStandby) "Tap the temple to start." else "Long press the temple to start.")
          else -> "MetaClaw" to "Starting…"
        }
    return Notification.Builder(this, CHANNEL_ID)
        .setContentTitle(title)
        .setContentText(text)
        .addAction(
            if (now.running) action(2, "Stop", ACTION_STOP_TALKING)
            else action(1, "Listen", ACTION_LISTEN)
        )
        .setSmallIcon(R.drawable.ic_stat)
        .setOngoing(true)
        .setContentIntent(open)
        .setCategory(Notification.CATEGORY_SERVICE)
        .build()
  }

  private fun acquireWakeLock() {
    if (wakeLock != null) return
    val power = getSystemService(Context.POWER_SERVICE) as PowerManager
    wakeLock =
        power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
          acquire(WAKELOCK_TIMEOUT_MS)
        }
  }

  private fun releaseWakeLock() {
    wakeLock?.let { if (it.isHeld) it.release() }
    wakeLock = null
  }
}
