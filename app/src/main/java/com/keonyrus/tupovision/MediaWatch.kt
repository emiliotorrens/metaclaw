package com.keonyrus.tupovision

import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.media.ToneGenerator
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Holds "notification access". Android requires it before an app may see other apps' media
 * sessions (standby), and it is how incoming messages reach [Engine.onIncomingMessage] when
 * "Read messages" is on. With that setting off, every notification is ignored unread.
 */
class MediaWatchService : NotificationListenerService() {
  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (!Engine.wantsMessages()) return
    val message = runCatching { IncomingMessage.from(this, sbn) }.getOrNull() ?: return
    Engine.onIncomingMessage(message)
  }
}

/**
 * One message notification, as much of it as the glasses need. Kept in memory only.
 * Reading it and replying through its own "Reply" action follows NotificationWatcher.kt in
 * Claude Glasses by martucc (MIT).
 */
data class IncomingMessage(
    val key: String,
    val pkg: String,
    val app: String,
    val sender: String,
    /** The conversation name for group chats, null for one-to-one chats. */
    val group: String?,
    val text: String,
    val postedAt: Long,
    val reply: Notification.Action?,
) {
  companion object {
    fun from(context: Context, sbn: StatusBarNotification): IncomingMessage? {
      if (sbn.packageName == context.packageName || sbn.isOngoing) return null
      val n = sbn.notification
      if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
      val extras = n.extras
      val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
      val conversation = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
      val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || conversation != null
      @Suppress("DEPRECATION")
      val last = extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle
      val text =
          last?.getCharSequence("text")?.toString()
              ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
              ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
              ?: return null
      if (text.isBlank()) return null
      val sender =
          (last?.getCharSequence("sender")?.toString()
              ?: if (isGroup) title?.let { it.substringAfter(": ", it) } else title)
              ?.takeIf { it.isNotBlank() } ?: return null
      val group = if (isGroup) (conversation ?: title?.let { it.substringBefore(": ", it) }) else null
      val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
      val app =
          MessageRule.APPS[sbn.packageName]
              ?: runCatching {
                    val pm = context.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
                  }
                  .getOrDefault(sbn.packageName)
      return IncomingMessage(sbn.key, sbn.packageName, app, sender, group, text.trim(), sbn.postTime, reply)
    }
  }

  /** Answers through the notification's own "Reply" button. False when it is gone. */
  fun sendReply(context: Context, text: String): Boolean {
    val action = reply ?: return false
    val inputs = action.remoteInputs ?: return false
    val intent = Intent()
    val results = Bundle()
    inputs.forEach { results.putCharSequence(it.resultKey, text) }
    RemoteInput.addResultsToIntent(inputs, intent, results)
    return try {
      action.actionIntent.send(context, 0, intent)
      true
    } catch (e: PendingIntent.CanceledException) {
      false
    }
  }
}

/**
 * Standby: start and stop the conversation from the glasses, phone in a pocket.
 *
 * The glasses cannot launch this app, but their tap-and-hold gesture can be assigned to "Music"
 * in the Meta AI app, which makes them ask a music app on the phone to play. Standby uses that
 * music app as a tripwire: when it starts playing while the phone is locked or its screen is off,
 * it is paused and the conversation toggles. Starting music by hand, with the phone in use, is
 * left alone, so the music app stays usable for music.
 *
 * Android does not say who asked the music app to play. A car, a watch or other headphones can
 * start it with the phone locked just as well, so a start also counts only while music goes to
 * the glasses: the Bluetooth audio device that was in use when standby was switched on.
 *
 * Every media session change is logged as package and state, never titles.
 */
object MediaWatch {
  const val DEFAULT_TRIGGER = "com.spotify.music"
  // One gesture causes a burst of session changes; it must toggle once.
  private const val DEBOUNCE_MS = 4000L
  private const val SILENCE_MS = 6000L

  private val handler = Handler(Looper.getMainLooper())
  private var manager: MediaSessionManager? = null
  private var component: ComponentName? = null
  private var triggerPackage = DEFAULT_TRIGGER
  private var armed = false
  private var lastTriggerAt = 0L
  private var lastIgnoredAt = 0L
  // The music app may start playing a moment after the gesture was handled; keep it quiet.
  private var silenceUntil = 0L
  private var appContext: Context? = null
  // The glasses as Android's two audio APIs name them; the two names can differ.
  private var glassesOutput = ""
  private var glassesRoute: String? = null
  private val watched = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
  // A music app reports the same state many times over; the log keeps only the changes.
  private val lastLogged = HashMap<String, Int>()

  private val sessionsListener =
      MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        onSessions(controllers.orEmpty())
      }

  val isOn: Boolean
    get() = manager != null

  fun hasAccess(context: Context): Boolean {
    val enabled =
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
    return enabled.split(":").any {
      ComponentName.unflattenFromString(it)?.packageName == context.packageName
    }
  }

  /** Bluetooth devices that music can play through right now, by name. */
  fun bluetoothOutputs(context: Context): List<String> {
    val audio = context.getSystemService(AudioManager::class.java)
    return runCatching {
          audio
              .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
              .filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    // While a call-audio link is up the glasses may only show up as SCO.
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
              }
              .map { it.productName?.toString().orEmpty() }
              .filter { it.isNotBlank() }
              .distinct()
        }
        .getOrDefault(emptyList())
  }

  /** Every output device as "type:name", for the log when standby cannot find the glasses. */
  fun describeOutputs(context: Context): String {
    val audio = context.getSystemService(AudioManager::class.java)
    return runCatching {
          audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString {
            "${it.type}:${it.productName}"
          }
        }
        .getOrDefault("?")
  }

  /** The Bluetooth device Android has selected for music, or null when it is not Bluetooth. */
  fun bluetoothRoute(context: Context): String? =
      runCatching {
            val route =
                context
                    .getSystemService(MediaRouter::class.java)
                    .getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            if (route.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH) {
              route.name?.toString()
            } else {
              null
            }
          }
          .getOrNull()

  /**
   * Call on the main thread, with the glasses on. [glasses] is the Bluetooth audio device to
   * follow, one of [bluetoothOutputs]. Returns false when notification access is missing.
   */
  fun start(context: Context, trigger: String, glasses: String): Boolean {
    if (manager != null) return true
    glassesOutput = glasses
    glassesRoute = bluetoothRoute(context)
    val sessions = context.getSystemService(MediaSessionManager::class.java)
    val listener = ComponentName(context, MediaWatchService::class.java)
    return try {
      sessions.addOnActiveSessionsChangedListener(sessionsListener, listener, handler)
      manager = sessions
      component = listener
      appContext = context.applicationContext
      triggerPackage = trigger.ifBlank { DEFAULT_TRIGGER }
      // Sessions that already exist are the baseline, not a gesture.
      armed = false
      lastLogged.clear()
      onSessions(sessions.getActiveSessions(listener))
      armed = true
      true
    } catch (e: SecurityException) {
      false
    }
  }

  fun stop() {
    val sessions = manager ?: return
    manager = null
    armed = false
    runCatching { sessions.removeOnActiveSessionsChangedListener(sessionsListener) }
    watched.values.forEach { (controller, callback) ->
      runCatching { controller.unregisterCallback(callback) }
    }
    watched.clear()
  }

  private fun onSessions(controllers: List<MediaController>) {
    val current = controllers.map { it.sessionToken }.toSet()
    for (token in watched.keys.filter { it !in current }) {
      watched.remove(token)?.let { (controller, callback) ->
        runCatching { controller.unregisterCallback(callback) }
        if (armed) Engine.log("Media: ${controller.packageName} session ended")
      }
    }
    for (controller in controllers) {
      if (controller.sessionToken in watched) continue
      val callback =
          object : MediaController.Callback() {
            override fun onPlaybackStateChanged(state: PlaybackState?) {
              onState(controller, state)
            }
          }
      controller.registerCallback(callback, handler)
      watched[controller.sessionToken] = controller to callback
      if (armed) {
        Engine.log(
            "Media: ${controller.packageName} session appeared, " +
                stateName(controller.playbackState),
        )
        if (controller.packageName == triggerPackage) trigger(controller)
      }
    }
  }

  private fun onState(controller: MediaController, state: PlaybackState?) {
    if (!armed) return
    val code = state?.state ?: -1
    if (lastLogged.put(controller.packageName, code) != code) {
      Engine.log("Media: ${controller.packageName} is ${stateName(state)}")
    }
    if (controller.packageName != triggerPackage || state == null) return
    if (state.state == PlaybackState.STATE_PLAYING && SystemClock.elapsedRealtime() < silenceUntil) {
      runCatching { controller.transportControls.pause() }
      return
    }
    // Asked to play: it either starts, or fails because nobody is signed in. Both count.
    val asked =
        state.state == PlaybackState.STATE_PLAYING ||
            state.state == PlaybackState.STATE_BUFFERING ||
            state.state == PlaybackState.STATE_CONNECTING ||
            state.state == PlaybackState.STATE_ERROR
    if (asked) trigger(controller)
  }

  private fun trigger(controller: MediaController) {
    val now = SystemClock.elapsedRealtime()
    if (now - lastTriggerAt < DEBOUNCE_MS) return
    if (!phonePutAway()) {
      // Someone is using the phone, so this is them starting music, not a gesture.
      if (now - lastIgnoredAt > DEBOUNCE_MS) {
        lastIgnoredAt = now
        Engine.log("Media: started with the phone in use, not treated as a gesture")
      }
      return
    }
    val context = appContext ?: return
    val outputs = bluetoothOutputs(context)
    val route = bluetoothRoute(context)
    val expectedRoute = glassesRoute
    val elsewhere =
        glassesOutput !in outputs || (route != null && expectedRoute != null && route != expectedRoute)
    if (elsewhere) {
      // A car or other headphones: whoever started the music, it was not meant for the glasses.
      if (now - lastIgnoredAt > DEBOUNCE_MS) {
        lastIgnoredAt = now
        val where = route ?: outputs.firstOrNull() ?: "the phone"
        Engine.log("Media: music goes to $where, not to $glassesOutput; not treated as a gesture")
      }
      return
    }
    lastTriggerAt = now
    silenceUntil = now + SILENCE_MS
    // The music was only a signal; nobody wants to hear it.
    runCatching { controller.transportControls.pause() }
    Engine.toggleFromGesture()
  }

  /** Locked or screen off: the phone is in a pocket, not in a hand. */
  private fun phonePutAway(): Boolean {
    val context = appContext ?: return false
    val power = context.getSystemService(PowerManager::class.java)
    val keyguard = context.getSystemService(KeyguardManager::class.java)
    return !power.isInteractive || keyguard.isKeyguardLocked
  }

  private fun stateName(state: PlaybackState?): String =
      when (state?.state) {
        null -> "no state"
        PlaybackState.STATE_NONE -> "none"
        PlaybackState.STATE_STOPPED -> "stopped"
        PlaybackState.STATE_PAUSED -> "paused"
        PlaybackState.STATE_PLAYING -> "playing"
        PlaybackState.STATE_BUFFERING -> "buffering"
        PlaybackState.STATE_CONNECTING -> "connecting"
        PlaybackState.STATE_ERROR -> "error"
        else -> "state ${state.state}"
      }

  /** A short tone in the glasses: high when the conversation starts, low when it stops. */
  fun beep(starting: Boolean) {
    Thread {
          runCatching {
            val tones = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            val tone = if (starting) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_NACK
            tones.startTone(tone, 250)
            Thread.sleep(400)
            tones.release()
          }
        }
        .start()
  }
}
