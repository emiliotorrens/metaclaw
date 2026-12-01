package com.keonyrus.tupovision

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Standby by a single tap on the temple, no music app needed.
 *
 * With nothing playing, a tap on the glasses is a "play" button, and Android hands it to the app
 * that played audio last. While MetaClaw is stopped or resting, this holds that place: it plays a
 * moment of silence through a media session shown as paused, and a "play" that reaches it starts
 * MetaClaw. When other audio plays (music, a call) that app takes the button back as usual; once
 * everything has been quiet for a while, the place is taken again.
 *
 * While MetaClaw is running the session is let go: the glasses then send taps to MetaClaw's camera
 * session (pause and resume), and stopping stays with the long press or the rest.
 *
 * Idea from GlassTap by hyperchat99999 (MIT), https://github.com/hyperchat99999/glasstap.
 */
object TapWatch {
  private const val CHECK_MS = 3000L
  // After other audio, wait like GlassTap does, so a tap right after pausing music resumes it.
  private const val QUIET_AFTER_OTHER_MS = 30_000L
  private const val QUIET_FIRST_MS = 2000L
  private const val TAP_DEBOUNCE_MS = 2000L
  private const val SILENCE_MS = 1500

  private val handler = Handler(Looper.getMainLooper())
  private var appContext: Context? = null
  private var session: MediaSession? = null
  private var audio: AudioManager? = null
  private var focus: AudioFocusRequest? = null
  private var track: AudioTrack? = null
  private var armed = false
  private var sawOther = false
  private var quietSince = 0L
  private var lastTap = 0L
  private var lastWait = ""

  val isOn: Boolean
    get() = session != null

  private val attributes =
      AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_MEDIA)
          .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
          .build()

  private val callback =
      object : MediaSession.Callback() {
        override fun onMediaButtonEvent(intent: Intent): Boolean {
          val event =
              intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java) ?: return true
          if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
              KeyEvent.KEYCODE_MEDIA_PLAY,
              KeyEvent.KEYCODE_MEDIA_PAUSE,
              KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
              KeyEvent.KEYCODE_HEADSETHOOK -> onTap(KeyEvent.keyCodeToString(event.keyCode))
              else -> Engine.log("Tap: ${KeyEvent.keyCodeToString(event.keyCode)} ignored")
            }
          }
          return true
        }

        override fun onPlay() = onTap("play")

        override fun onPause() = onTap("pause")
      }

  private val check =
      object : Runnable {
        override fun run() {
          tick()
          handler.postDelayed(this, CHECK_MS)
        }
      }

  /** Call on the main thread. */
  fun start(context: Context) {
    if (session != null) return
    appContext = context.applicationContext
    audio = context.getSystemService(AudioManager::class.java)
    session =
        MediaSession(context, "MetaClaw tap").apply {
          setCallback(callback, handler)
          setState(this, PlaybackState.STATE_PAUSED)
        }
    armed = false
    sawOther = false
    quietSince = 0L
    lastWait = ""
    handler.post(check)
  }

  fun stop() {
    handler.removeCallbacks(check)
    stopSilence()
    session?.let {
      runCatching { it.isActive = false }
      runCatching { it.release() }
    }
    session = null
    armed = false
    Engine.log("Tap standby off")
  }

  private fun tick() {
    val session = session ?: return
    if (Engine.state.value.running) {
      // MetaClaw's camera session takes the taps now.
      if (armed || session.isActive) {
        armed = false
        runCatching { session.isActive = false }
      }
      quietSince = 0L
      sawOther = false
      return
    }
    val busy = otherAudio()
    if (busy) {
      if (armed) Engine.log("Tap: other audio is playing, its taps go to it")
      armed = false
      sawOther = true
      quietSince = 0L
      waitLog("Tap: waiting for other audio to finish")
      return
    }
    if (armed) return
    val now = SystemClock.elapsedRealtime()
    if (quietSince == 0L) quietSince = now
    val wait = if (sawOther) QUIET_AFTER_OTHER_MS else QUIET_FIRST_MS
    if (now - quietSince < wait) return
    arm()
  }

  private fun waitLog(text: String) {
    if (text == lastWait) return
    lastWait = text
    Engine.log(text)
  }

  /** Music, a call, the mic in use: anything that should keep the tap for itself. */
  private fun otherAudio(): Boolean {
    val am = audio ?: return false
    if (am.mode != AudioManager.MODE_NORMAL) return true
    val ownPlaying = track != null
    if (am.activePlaybackConfigurations.size > (if (ownPlaying) 1 else 0)) return true
    if (!ownPlaying && am.isMusicActive) return true
    return am.activeRecordingConfigurations.isNotEmpty()
  }

  private fun arm() {
    val session = session ?: return
    val am = audio ?: return
    val request =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener({}, handler)
            .build()
    if (am.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
      waitLog("Tap: could not get the audio focus; trying again")
      return
    }
    focus = request
    setState(session, PlaybackState.STATE_PAUSED)
    session.isActive = true
    val played = playSilence()
    armed = true
    lastWait = ""
    Engine.log("Tap standby ready: one tap on the temple starts MetaClaw" +
        if (played) "" else " (the silent sound failed; taps may go to another app)")
  }

  /** A short silent sound makes this the last app that played, so the button comes here. */
  private fun playSilence(): Boolean {
    stopSilence()
    return runCatching {
          val rate = 16000
          val frames = rate * SILENCE_MS / 1000
          val t =
              AudioTrack.Builder()
                  .setAudioAttributes(attributes)
                  .setAudioFormat(
                      AudioFormat.Builder()
                          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                          .setSampleRate(rate)
                          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                          .build(),
                  )
                  .setBufferSizeInBytes(frames * 2)
                  .setTransferMode(AudioTrack.MODE_STATIC)
                  .build()
          t.write(ShortArray(frames), 0, frames)
          t.play()
          track = t
          handler.postDelayed({ if (track === t) stopSilence() }, SILENCE_MS + 300L)
          true
        }
        .getOrDefault(false)
  }

  private fun stopSilence() {
    track?.let {
      runCatching { it.stop() }
      runCatching { it.release() }
    }
    track = null
    focus?.let { f -> audio?.let { runCatching { it.abandonAudioFocusRequest(f) } } }
    focus = null
  }

  private fun onTap(how: String) {
    val now = SystemClock.elapsedRealtime()
    if (now - lastTap < TAP_DEBOUNCE_MS) return
    lastTap = now
    if (Engine.state.value.running) {
      Engine.log("Tap ($how) while MetaClaw is running: left to the glasses session")
      return
    }
    Engine.log("Tap ($how): starting MetaClaw")
    armed = false
    session?.let { runCatching { it.isActive = false } }
    Engine.toggleFromGesture()
  }

  private fun setState(session: MediaSession, state: Int) {
    session.setPlaybackState(
        PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE,
            )
            .setState(state, 0, 1.0f)
            .build(),
    )
  }
}
