package com.keonyrus.tupovision

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.Stream
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.removeCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.selectors.DeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.inputs.Inputs
import com.meta.wearable.dat.inputs.addInputs
import com.meta.wearable.dat.inputs.removeInputs
import com.meta.wearable.dat.inputs.types.InputEvent
import com.meta.wearable.dat.inputs.types.InputSource
import com.meta.wearable.dat.inputs.types.InputsConfiguration
import com.meta.wearable.dat.inputs.types.InputsState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

const val DEFAULT_MODEL = "gpt-6.1-sol"

/** Shown until the account's own list is read from the API. */
val FALLBACK_MODELS: List<String> = listOf("gpt-6.1-sol", "gpt-6-sol", "gpt-6-luna")

enum class Phase(val label: String) {
  IDLE("Stopped"),
  CONNECTING("Connecting"),
  LISTENING("Listening"),
  THINKING("Thinking"),
  SPEAKING("Speaking"),
  PAUSED("Paused"),
}

data class UiState(
    val metaInstalled: Boolean = false,
    val permissionsGranted: Boolean = false,
    val registration: String = "—",
    val registered: Boolean = false,
    val deviceCount: Int = 0,
    val hasActiveDevice: Boolean = false,
    val signedIn: Boolean = false,
    val loginInProgress: Boolean = false,
    val running: Boolean = false,
    val phase: Phase = Phase.IDLE,
    val sessionState: String = "—",
    val streamState: String = "—",
    val frameInfo: String = "—",
    val partial: String = "",
    val question: String = "",
    val answer: String = "",
    val latencyMs: Long? = null,
    val frame: Bitmap? = null,
    val error: String? = null,
    val model: String = DEFAULT_MODEL,
    val models: List<String> = FALLBACK_MODELS,
    val glassesMic: Boolean = true,
    val photoMode: Boolean = false,
    val wakeWord: String = "",
    val language: String = "en-US",
    /** True: live voice through Gemini Live. False: ChatGPT plan with on-phone speech. */
    val liveMode: Boolean = false,
    /** MetaClaw: questions go to your own agent through the bridge. Wins over [liveMode]. */
    val clawMode: Boolean = true,
    val clawUrl: String = "",
    val clawTokenSet: Boolean = false,
    /** MetaClaw: wait for the wake phrase with the on-phone Vosk model instead of speech recognition. */
    val offlineWake: Boolean = true,
    /** Prefer a male text-to-speech voice, like the agentring phone line. */
    val maleVoice: Boolean = true,
    /** MetaClaw: close the glasses session after two minutes without questions, for Hey Meta. */
    val idleRest: Boolean = true,
    /** MetaClaw: after an answer, listen a few seconds for a follow-up without the wake phrase. */
    val followUp: Boolean = true,
    /** Send where the phone is with each question to your agent. */
    val shareLocation: Boolean = true,
    /** False when the APK was built without the wake-word model. */
    val offlineWakeAvailable: Boolean = false,
    /** Only the owner's voice opens it: the wake phrase is checked against a voice print. */
    val onlyMyVoice: Boolean = false,
    val voiceEnrolled: Boolean = false,
    val voiceIdAvailable: Boolean = false,
    val enrollingVoice: Boolean = false,
    val geminiKeySet: Boolean = false,
    val bargeIn: Boolean = true,
    /** A gesture on the glasses starts and stops the conversation. Not kept across restarts. */
    val standby: Boolean = false,
    /** MetaClaw: voice released after a while without questions, so "Hey Meta" works again. */
    val resting: Boolean = false,
    val standbyAudio: String = "",
    /** Whether the user has granted the access needed to watch other apps' media sessions. */
    val mediaAccess: Boolean = false,
    val triggerPackage: String = MediaWatch.DEFAULT_TRIGGER,
    /** Standby starts from a single tap on the temple instead of the music-app long press. */
    val tapStandby: Boolean = false,
    /** MetaClaw: read incoming messages aloud in the glasses while it is listening. */
    val readMessages: Boolean = false,
    /** Packages whose messages are read, out of [MessageRule.APPS]. */
    val messageApps: Set<String> = MessageRule.DEFAULT_APPS,
    val messageGroups: Boolean = false,
    /** False: only who wrote and from which app, not the text. */
    val messageText: Boolean = true,
    /** After a message, "responde que…" answers it, read back and sent only after a yes. */
    val messageReply: Boolean = true,
    /** Comma-separated names (people or groups) that are never read. */
    val messageMuted: String = "",
    /** The double tap on the temple, through Meta's experimental inputs module. */
    val gestures: Boolean = false,
    val gestureAction: GestureAction = GestureAction.SEE,
    val gesturePhrase: String = "",
    val log: List<String> = emptyList(),
)

/**
 * The whole assistant: glasses session and camera, the listen → ask → speak loop, and the state the
 * screen shows. It outlives the activity so the conversation continues with the screen off.
 * Everything here runs on the main thread unless a block says otherwise.
 */
object Engine {
  private const val TAG = "TupoVision"
  private const val PREFS = "settings"
  private const val META_AI_PACKAGE = "com.facebook.stella"
  private const val MAX_HISTORY = 6
  private const val MAX_LOG = 200
  private const val PHOTO_TIMEOUT_MS = 3000L
  private const val SAVE_PHOTO_TIMEOUT_MS = 8000L
  private const val STREAM_WAIT_MS = 10_000L
  private const val GEMINI_KEY = "gemini_api_key"
  private const val CLAW_TOKEN = "claw_bridge_token"
  private const val DEFAULT_WAKE = "hey claw, oye claw"
  // If the agent has not answered by then, say a short "let me see" and start the thinking chime.
  // Quick answers arrive before it and skip both.
  private const val CLAW_FILLER_MS = 1200L
  // MetaClaw: after this long without a question the glasses microphone is released. While the
  // app holds it as a Bluetooth call, the glasses do not answer "Hey Meta".
  private const val CLAW_IDLE_REST_MS = 2L * 60L * 1000L
  // How long it keeps listening for a follow-up after an answer, without the wake phrase.
  private const val CLAW_FOLLOW_UP_MS = 8000L
  // Messages waiting to be read while a question is being answered; older ones are dropped.
  private const val MAX_QUEUED_MESSAGES = 3
  // A notification posted longer ago than this is an old one shown again, not a new message.
  private const val MESSAGE_FRESH_MS = 2L * 60L * 1000L
  // One spoken "still on it" for very long waits, so a hang is told apart from a slow web search.
  private const val CLAW_SLOW_NOTICE_MS = 30_000L
  // Lighter than the per-question frame: one of these goes up every second.
  private const val LIVE_JPEG_QUALITY = 65
  // A session that has not started by then is treated as stuck and opened again.
  private const val SESSION_START_TIMEOUT_MS = 20_000L
  // After the glasses drop the session, how long it keeps trying before stopping for good.
  private const val RECONNECT_GIVE_UP_MS = 15L * 60L * 1000L
  // Back from a pause without video: the voice carries on without the picture after this long.
  private const val RESUME_WITHOUT_VIDEO_MS = 4000L
  /** How long a picture waits for a camera that was let go to open again. */
  private const val CAMERA_OPEN_WAIT_MS = 8000L
  // Live voice with the agent: how long Gemini waits for the agent before saying it is still on it.
  private const val LIVE_CLAW_WAIT_MS = 25_000L
  // Let Gemini say its "let me see" before the waiting tune starts.
  private const val LIVE_CHIME_DELAY_MS = 1200L
  private const val LIVE_CLAW_VOICE = "Charon"
  // Live voice with the wake phrase: Gemini closes after this long with nobody talking.
  private const val LIVE_SILENCE_MS = 10_000L
  private const val LIVE_MAX_ASKS = 2
  private const val ACTIVE_PHRASE_MAX_MS = 6000L
  // "Only my voice": seconds of talking recorded for the voice print.
  private const val VOICE_ENROLL_S = 9
  // Gestures: asked for right as the session starts, the glasses fail without saying so.
  private const val INPUTS_START_DELAY_MS = 1000L
  private const val INPUTS_RETRY_DELAY_MS = 1500L
  private const val INPUTS_MAX_RETRIES = 5
  // Gestures that worked for this long start the count of retries again.
  private const val INPUTS_STABLE_MS = 30_000L
  // How long a paused video waits to learn whether a double tap paused it, and how close they are.
  private const val TAP_SETTLE_MS = 700L
  private const val TAP_NEAR_MS = 1500L
  // Between letting one listener go and the next one taking the microphone.
  private const val MIC_HANDOVER_MS = 300L

  val REQUIRED_PERMISSIONS: Array<String> =
      arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)

  private lateinit var app: Application
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val _state = MutableStateFlow(UiState())
  val state: StateFlow<UiState> = _state.asStateFlow()

  private val logLines = ArrayDeque<String>()
  private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

  // Glasses
  private var wearablesReady = false
  private val selector: DeviceSelector by lazy { AutoDeviceSelector() }
  private var session: DeviceSession? = null
  private var camera: Camera? = null
  private var stream: Stream? = null
  private val sessionJobs = ArrayList<Job>()
  private val cameraJobs = ArrayList<Job>()
  private var sessionStarted = false
  @Volatile private var streaming = false
  // Gestures on the temple: one job holds the attach and its collectors.
  private var inputs: Inputs? = null
  private var inputsJob: Job? = null
  private var inputsRetries = 0
  private var inputsActiveAt = 0L
  private var lastDoubleTapAt = 0L
  private var lastDragLogAt = 0L
  private var serviceStarted = false
  // Reconnection: the loop that reopens a dropped session, the watchdog on a session that never
  // starts, and whether the voice paused only because the glasses' audio link dropped.
  private var reconnectJob: Job? = null
  private var startWatchJob: Job? = null
  private var audioLost = false
  private var audioWatchRegistered = false
  // Live voice with the agent: questions Gemini passed to the agent, by tool call id.
  private val liveTools = mutableMapOf<String, Job>()
  // Questions the user is waiting on; until they are answered only a stop word is listened to.
  private val liveAsking = mutableMapOf<String, GeminiLive>()

  // Voice
  private var stt: Stt? = null
  private var tts: Tts? = null
  private var voiceActive = false
  private var turnJob: Job? = null
  private var idleJob: Job? = null
  private var lastActivityAt = 0L
  private var errorStreak = 0
  // Offline wake phrase: the listener, and whether the current utterance follows a wake phrase.
  private var hotword: Hotword? = null
  private var wakeJob: Job? = null
  private var wokeOffline = false
  // Open after an answer: the next thing you say goes to the agent without the wake phrase.
  private var followUpJob: Job? = null
  // Messages to read aloud, the one just read (open to "responde que…"), and a reply waiting for
  // its yes. Memory only, and dropped whenever the voice pauses.
  private val messageQueue = ArrayDeque<IncomingMessage>()
  private val messagesSeen = ArrayDeque<String>()
  private var replyTarget: IncomingMessage? = null
  private var replyDraft: Pair<IncomingMessage, String>? = null
  // Set when the offline model failed this session; speech recognition takes over until restart.
  private var offlineWakeBroken = false
  private var voiceId: VoiceId? = null
  private var voicePrint: FloatArray? = null
  private val history = ArrayDeque<Turn>()

  // Live voice
  private var live: GeminiLive? = null
  private var liveHandle: String? = null
  // 0: full setup resuming the last session, 1: full setup from scratch, 2: bare minimum.
  private var liveAttempt = 0
  private var liveDrops = 0
  private var liveTurnDone = true
  // Live voice opened by the wake phrase: Gemini only hears you between "oye Claw" and a silence.
  private var liveWaking = false
  // ask_claw calls since the user last spoke (loop guard).
  private var liveAsksSinceUser = 0
  private var liveSilenceJob: Job? = null
  private var liveLastActivity = 0L
  private var liveBeepOnReady = false
  // Things for Gemini to say while it is closed (a late answer, a message): they open it.
  private val pendingLiveNotes = mutableListOf<String>()

  // ---- setup ----

  fun attach(application: Application) {
    app = application
    val prefs = prefs()
    update {
      it.copy(
          signedIn = ChatGptAuth.isSignedIn(app),
          model = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL,
          glassesMic = prefs.getBoolean("glasses_mic", true),
          photoMode = prefs.getBoolean("photo_mode", false),
          wakeWord = prefs.getString("wake_word", DEFAULT_WAKE) ?: DEFAULT_WAKE,
          language = prefs.getString("language", null) ?: Locale.getDefault().toLanguageTag(),
          geminiKeySet = SecureStore.get(app, GEMINI_KEY) != null,
          liveMode = prefs.getBoolean("live_mode", false),
          clawMode = prefs.getBoolean("claw_mode", true),
          clawUrl = prefs.getString("claw_url", "") ?: "",
          clawTokenSet = SecureStore.get(app, CLAW_TOKEN) != null,
          offlineWake = prefs.getBoolean("offline_wake", true),
          maleVoice = prefs.getBoolean("male_voice", true),
          idleRest = prefs.getBoolean("idle_rest", true),
          followUp = prefs.getBoolean("follow_up", true),
          shareLocation = prefs.getBoolean("share_location", true),
          offlineWakeAvailable = Hotword(app).available(),
          onlyMyVoice = prefs.getBoolean("only_my_voice", false),
          voiceEnrolled = VoiceId.decode(prefs.getString("voice_print", null)) != null,
          voiceIdAvailable = VoiceId(app).available(),
          bargeIn = prefs.getBoolean("barge_in", true),
          triggerPackage =
              prefs.getString("trigger_package", null) ?: MediaWatch.DEFAULT_TRIGGER,
          tapStandby = prefs.getBoolean("tap_standby", false),
          readMessages = prefs.getBoolean("read_messages", false),
          messageApps =
              prefs.getStringSet("message_apps", null)?.toSet() ?: MessageRule.DEFAULT_APPS,
          messageGroups = prefs.getBoolean("message_groups", false),
          messageText = prefs.getBoolean("message_text", true),
          messageReply = prefs.getBoolean("message_reply", true),
          messageMuted = prefs.getString("message_muted", "") ?: "",
          gestures = prefs.getBoolean("gestures", false),
          gestureAction = GestureAction.of(prefs.getString("gesture_action", null)),
          gesturePhrase = prefs.getString("gesture_phrase", "") ?: "",
      )
    }
    refreshEnvironment()
    if (_state.value.signedIn) refreshModels()
  }

  /** Re-reads what can change while the app is in the background: installs and permissions. */
  fun refreshEnvironment() {
    val metaInstalled =
        runCatching { app.packageManager.getPackageInfo(META_AI_PACKAGE, 0) }.isSuccess
    val granted =
        REQUIRED_PERMISSIONS.all {
          app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }
    update {
      it.copy(
          metaInstalled = metaInstalled,
          permissionsGranted = granted,
          mediaAccess = MediaWatch.hasAccess(app),
      )
    }
    if (granted) ensureWearables()
    // Standby is remembered: after an update or a restart it comes back on by itself.
    if (granted && !_state.value.standby && prefs().getBoolean("standby", false)) {
      setStandby(true, quiet = true)
    }
  }

  /** The SDK may only be touched after Bluetooth permission is granted. */
  private fun ensureWearables() {
    if (wearablesReady) return
    wearablesReady = true
    watchAudioDevices()
    Wearables.initialize(app).onFailure { error, _ ->
      log("Glasses SDK failed to start: ${error.description}")
    }
    scope.launch {
      Wearables.registrationState.collect { value ->
        update {
          it.copy(
              registration = value.toString(),
              registered = value == RegistrationState.REGISTERED,
          )
        }
      }
    }
    scope.launch {
      Wearables.devices.collect { devices -> update { it.copy(deviceCount = devices.size) } }
    }
    scope.launch {
      selector.activeDeviceFlow().collect { device ->
        update { it.copy(hasActiveDevice = device != null) }
      }
    }
  }

  fun register(activity: Activity) {
    if (!wearablesReady) {
      fail("Grant the Bluetooth and microphone permissions first")
      return
    }
    Wearables.startRegistration(activity)
  }

  fun unregister(activity: Activity) {
    if (wearablesReady) Wearables.startUnregistration(activity)
  }

  // ---- ChatGPT ----

  private var loginJob: Job? = null

  /** A second call while a sign-in is pending drops it and starts a fresh one. */
  fun signIn(activity: Activity) {
    loginJob?.cancel()
    update { it.copy(loginInProgress = true, error = null) }
    val job =
        scope.launch(start = CoroutineStart.LAZY) {
          try {
            ChatGptAuth.login(
                context = app,
                openBrowser = { url -> openInBrowser(activity, url) },
                onCodeReceived = { bringToFront() },
                log = { message -> log(message) },
            )
            update { it.copy(signedIn = true) }
            log("ChatGPT connected")
            bringToFront()
            refreshModels()
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            val offline = e is java.net.UnknownHostException || e is java.net.ConnectException
            if (offline) {
              // Measured before returning to the screen, so it shows what the app saw.
              log("Network as the app sees it: " + NetDiag.report(app))
              fail(
                  "ChatGPT sign-in: the browser signed in, but the app itself could not reach " +
                      "auth.openai.com. Details are in the log below.",
              )
            } else {
              fail("ChatGPT sign-in: ${e.message}")
            }
            bringToFront()
          } finally {
            if (loginJob === coroutineContext[Job]) update { it.copy(loginInProgress = false) }
          }
        }
    loginJob = job
    job.start()
  }

  fun signOut() {
    if (_state.value.running) stop()
    ChatGptAuth.signOut(app)
    update { it.copy(signedIn = false) }
    log("Signed out of ChatGPT. You can also revoke the app in ChatGPT settings.")
  }

  private fun openInBrowser(activity: Activity, url: Uri) {
    try {
      CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(activity, url)
    } catch (e: Exception) {
      activity.startActivity(Intent(Intent.ACTION_VIEW, url))
    }
  }

  /** Closes the sign-in tab by returning to the app's own screen. */
  private fun bringToFront() {
    runCatching {
      app.startActivity(
          Intent(app, MainActivity::class.java)
              .addFlags(
                  Intent.FLAG_ACTIVITY_NEW_TASK or
                      Intent.FLAG_ACTIVITY_CLEAR_TOP or
                      Intent.FLAG_ACTIVITY_SINGLE_TOP,
              ),
      )
    }
  }

  private fun refreshModels() {
    scope.launch {
      try {
        val token = ChatGptAuth.accessToken(app)
        val ids = Responses.listModels(token).filter { it.startsWith("gpt") }
        if (ids.isNotEmpty()) {
          update { state ->
            state.copy(
                models = ids,
                model = if (state.model in ids) state.model else pickDefault(ids),
            )
          }
          log("Models available on your plan: ${ids.size}")
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log("Could not load the model list: ${e.message}")
      }
    }
  }

  private fun pickDefault(ids: List<String>): String =
      ids.firstOrNull { it == DEFAULT_MODEL } ?: ids.firstOrNull { "sol" in it } ?: ids.first()

  // ---- settings ----

  fun setModel(value: String) {
    update { it.copy(model = value) }
    prefs().edit().putString("model", value).apply()
  }

  fun setGlassesMic(value: Boolean) {
    update { it.copy(glassesMic = value) }
    prefs().edit().putBoolean("glasses_mic", value).apply()
  }

  fun setPhotoMode(value: Boolean) {
    update { it.copy(photoMode = value) }
    prefs().edit().putBoolean("photo_mode", value).apply()
  }

  fun setWakeWord(value: String) {
    update { it.copy(wakeWord = value) }
    prefs().edit().putString("wake_word", value).apply()
  }

  fun setLanguage(value: String) {
    update { it.copy(language = value) }
    prefs().edit().putString("language", value).apply()
  }

  fun setLiveMode(value: Boolean) {
    update { it.copy(liveMode = value) }
    prefs().edit().putBoolean("live_mode", value).apply()
  }

  fun setClawMode(value: Boolean) {
    update { it.copy(clawMode = value) }
    prefs().edit().putBoolean("claw_mode", value).apply()
  }

  fun setShareLocation(value: Boolean) {
    update { it.copy(shareLocation = value) }
    prefs().edit().putBoolean("share_location", value).apply()
  }

  fun setFollowUp(value: Boolean) {
    update { it.copy(followUp = value) }
    prefs().edit().putBoolean("follow_up", value).apply()
  }

  fun setReadMessages(value: Boolean) {
    update { it.copy(readMessages = value) }
    prefs().edit().putBoolean("read_messages", value).apply()
    if (!value) clearMessages()
  }

  fun setMessageApp(pkg: String, on: Boolean) {
    val apps = if (on) _state.value.messageApps + pkg else _state.value.messageApps - pkg
    update { it.copy(messageApps = apps) }
    prefs().edit().putStringSet("message_apps", apps).apply()
  }

  fun setMessageGroups(value: Boolean) {
    update { it.copy(messageGroups = value) }
    prefs().edit().putBoolean("message_groups", value).apply()
  }

  fun setMessageText(value: Boolean) {
    update { it.copy(messageText = value) }
    prefs().edit().putBoolean("message_text", value).apply()
  }

  fun setMessageReply(value: Boolean) {
    update { it.copy(messageReply = value) }
    prefs().edit().putBoolean("message_reply", value).apply()
  }

  fun setMessageMuted(value: String) {
    update { it.copy(messageMuted = value) }
    prefs().edit().putString("message_muted", value).apply()
  }

  /** Takes effect at once, also in the middle of a conversation. */
  fun setGestures(value: Boolean) {
    update { it.copy(gestures = value) }
    prefs().edit().putBoolean("gestures", value).apply()
    inputsRetries = 0
    val current = session
    if (value && current != null && sessionStarted) startInputs(current) else if (!value) stopInputs()
  }

  fun setGestureAction(value: GestureAction) {
    update { it.copy(gestureAction = value) }
    prefs().edit().putString("gesture_action", value.id).apply()
  }

  fun setGesturePhrase(value: String) {
    update { it.copy(gesturePhrase = value) }
    prefs().edit().putString("gesture_phrase", value).apply()
  }

  fun setIdleRest(value: Boolean) {
    update { it.copy(idleRest = value) }
    prefs().edit().putBoolean("idle_rest", value).apply()
    // Counting starts now, so switching it on mid-conversation does not rest at once.
    lastActivityAt = SystemClock.elapsedRealtime()
  }

  fun setMaleVoice(value: Boolean) {
    update { it.copy(maleVoice = value) }
    prefs().edit().putBoolean("male_voice", value).apply()
  }

  fun setOnlyMyVoice(value: Boolean) {
    update { it.copy(onlyMyVoice = value) }
    prefs().edit().putBoolean("only_my_voice", value).apply()
  }

  /** Forgets the voice print; anyone's wake phrase works again. */
  fun forgetVoice() {
    prefs().edit().remove("voice_print").putBoolean("only_my_voice", false).apply()
    voicePrint = null
    update { it.copy(voiceEnrolled = false, onlyMyVoice = false) }
    log("Voice print deleted: any voice opens it again")
  }

  /**
   * Records nine seconds of the owner talking, on the glasses when they are connected, and keeps
   * a voice print from it. Only the print stays on the phone, never the audio.
   */
  fun enrollVoice() {
    if (_state.value.enrollingVoice || !_state.value.voiceIdAvailable) return
    update { it.copy(enrollingVoice = true) }
    scope.launch {
      val wasWaiting = wakeJob?.isActive == true
      wakeJob?.cancel()
      wakeJob = null
      delay(300)
      val input = AudioRouter.inputDevice(app)
      log("Recording your voice for ${VOICE_ENROLL_S} s on the ${if (input != null) "glasses" else "phone"} microphone: after the beep say oye Claw and keep talking")
      beep()
      try {
        val id = voiceId ?: VoiceId(app).also { voiceId = it }
        val pcm = id.record(input, VOICE_ENROLL_S)
        val (print, pieces) = withContext(Dispatchers.Default) { id.enroll(pcm) }
        voicePrint = print
        prefs().edit().putString("voice_print", VoiceId.encode(print)).putBoolean("only_my_voice", true).apply()
        update { it.copy(voiceEnrolled = true, onlyMyVoice = true) }
        log("Voice print saved from ${pieces} pieces: only your voice opens it now")
        MediaWatch.beep(starting = false)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log("Could not record your voice: ${e.message}")
      } finally {
        update { it.copy(enrollingVoice = false) }
      }
      if (voiceActive && wasWaiting) {
        val key = SecureStore.get(app, GEMINI_KEY)
        if (liveWaking && key != null) liveWaitWake(key) else listenForWake()
      }
    }
  }

  /** The check for the wake phrase when "Only my voice" is on, else null. */
  private fun voiceCheck(): ((ShortArray) -> Boolean)? {
    val s = _state.value
    if (!s.onlyMyVoice || !s.voiceIdAvailable) return null
    val print =
        voicePrint ?: VoiceId.decode(prefs().getString("voice_print", null))?.also { voicePrint = it }
        ?: return null
    val id = voiceId ?: VoiceId(app).also { voiceId = it }
    return { clip ->
      val score = runCatching { id.score(clip, print) }.getOrElse {
        log("Voice check failed (${it.message}), letting it through")
        1f
      }
      val ok = score >= VoiceId.THRESHOLD
      log("Voice check %.2f (needs %.2f): ${if (ok) "it is you" else "not your voice, ignored"}".format(score, VoiceId.THRESHOLD))
      ok
    }
  }

  fun setOfflineWake(value: Boolean) {
    update { it.copy(offlineWake = value) }
    prefs().edit().putBoolean("offline_wake", value).apply()
  }

  fun setClawUrl(value: String) {
    val url = Claw.normalizeUrl(value)
    update { it.copy(clawUrl = url) }
    prefs().edit().putString("claw_url", url).apply()
  }

  /** The token stays on this phone, encrypted; it is only ever sent to your bridge. */
  fun setClawToken(value: String) {
    val token = value.trim()
    if (token.isEmpty()) return
    SecureStore.put(app, CLAW_TOKEN, token)
    update { it.copy(clawTokenSet = true) }
    log("Bridge token saved")
  }

  fun clearClawToken() {
    if (_state.value.running && _state.value.clawMode) stop()
    SecureStore.put(app, CLAW_TOKEN, null)
    update { it.copy(clawTokenSet = false) }
    log("Bridge token deleted")
  }

  fun testClaw() {
    val url = _state.value.clawUrl
    val token = SecureStore.get(app, CLAW_TOKEN)
    if (url.isEmpty() || token == null) {
      fail("Set the bridge address and token first")
      return
    }
    scope.launch {
      val problem = Claw.check(url, token)
      if (problem == null) log("Bridge reachable at $url") else fail("Bridge: $problem")
    }
  }

  fun setBargeIn(value: Boolean) {
    update { it.copy(bargeIn = value) }
    prefs().edit().putBoolean("barge_in", value).apply()
  }

  /** The key stays on this phone, encrypted; it is only ever sent to Google. */
  fun setGeminiKey(value: String) {
    val key = value.trim()
    if (key.isEmpty()) return
    SecureStore.put(app, GEMINI_KEY, key)
    update { it.copy(geminiKeySet = true) }
    setLiveMode(true)
    log("Gemini key saved, live voice is on")
  }

  fun clearGeminiKey() {
    if (_state.value.running && _state.value.liveMode) stop()
    SecureStore.put(app, GEMINI_KEY, null)
    update { it.copy(geminiKeySet = false) }
    setLiveMode(false)
    log("Gemini key deleted")
  }

  /** Change with standby off: the two ways to listen for the glasses are set up differently. */
  fun setTapStandby(value: Boolean) {
    if (_state.value.standby) return
    update { it.copy(tapStandby = value) }
    prefs().edit().putBoolean("tap_standby", value).apply()
  }

  fun setTriggerPackage(value: String) {
    update { it.copy(triggerPackage = value) }
    prefs().edit().putString("trigger_package", value).apply()
  }

  /**
   * Must be switched on from the screen: the background service has to start while the app is
   * visible to be allowed to use the microphone later, when a gesture starts the conversation.
   */
  fun setStandby(value: Boolean) = setStandby(value, quiet = false)

  /** [quiet]: re-arming at app start, so a missing pair of glasses is not an error. */
  private fun setStandby(value: Boolean, quiet: Boolean) {
    if (value == _state.value.standby) return
    if (!quiet) prefs().edit().putBoolean("standby", value).apply()
    if (!value) {
      MediaWatch.stop()
      TapWatch.stop()
      update { it.copy(standby = false, standbyAudio = "") }
      if (!_state.value.running && serviceStarted) {
        KeepAliveService.stop(app)
        serviceStarted = false
      }
      log("Standby off")
      return
    }
    if (!wearablesReady) {
      fail("Grant the Bluetooth and microphone permissions first")
      return
    }
    // Standby follows one audio device, so a car or other headphones cannot set it off.
    val glasses =
        MediaWatch.bluetoothOutputs(app).let { outputs ->
          GlassesAudio.pick(outputs).let { if (it >= 0) outputs[it] else null }
        } ?: MediaWatch.bluetoothRoute(app)
    if (glasses == null) {
      if (quiet) return
      log("Standby: no Bluetooth audio output among ${MediaWatch.describeOutputs(app)}")
      fail("Put the glasses on first: standby follows the Bluetooth audio device in use now")
      return
    }
    val tap = _state.value.tapStandby
    if (!tap && !MediaWatch.start(app, _state.value.triggerPackage.trim(), glasses)) {
      if (quiet) return
      fail("Standby needs notification access. Grant it with the button under the switch.")
      return
    }
    try {
      if (!serviceStarted) KeepAliveService.start(app)
      serviceStarted = true
    } catch (e: Exception) {
      MediaWatch.stop()
      fail("Could not start standby: ${e.message}")
      return
    }
    if (tap) TapWatch.start(app)
    update { it.copy(standby = true, standbyAudio = glasses) }
    if (tap) {
      log("Standby on: a single tap on the temple starts MetaClaw ($glasses)")
    } else {
      log("Standby on, watching ${_state.value.triggerPackage.trim()} while music goes to $glasses")
    }
  }

  /** Called when the standby gesture arrives from the glasses. */
  fun toggleFromGesture() {
    if (!_state.value.running && _state.value.resting) {
      log("Gesture: listening again")
      MediaWatch.beep(starting = true)
      resumeListening()
      return
    }
    if (_state.value.running) {
      log("Gesture: stopping")
      MediaWatch.beep(starting = false)
      stop()
    } else {
      log("Gesture: starting")
      MediaWatch.beep(starting = true)
      start(null)
    }
  }

  fun clearError() {
    update { it.copy(error = null) }
  }

  fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }

  // ---- conversation: glasses side ----

  /**
   * Starts the conversation. [requestPermission] opens the Meta AI app to ask for camera access,
   * which needs the activity, so the screen passes it in. A start from a gesture has no screen
   * and passes null; camera access must already have been granted then.
   */
  fun start(requestPermission: (suspend (Permission) -> PermissionStatus)?) {
    if (_state.value.running) return
    val claw = _state.value.clawMode
    if (claw && (_state.value.clawUrl.isEmpty() || !_state.value.clawTokenSet)) {
      fail("Set the bridge address and token first")
      return
    }
    if (_state.value.liveMode && !_state.value.geminiKeySet) {
      fail("Save a Gemini API key first")
      return
    }
    if (!claw && !_state.value.liveMode && !_state.value.signedIn) {
      fail("Sign in to ChatGPT first")
      return
    }
    if (!wearablesReady) {
      fail("Grant the Bluetooth and microphone permissions first")
      return
    }
    if (claw && !_state.value.resting) Claw.newConversation()
    update { it.copy(running = true, resting = false, phase = Phase.CONNECTING, error = null) }
    scope.launch {
      var granted = false
      Wearables.checkPermissionStatus(Permission.CAMERA)
          .onSuccess { status ->
            granted = status == PermissionStatus.Granted
            // A start from the glasses cannot ask, so the answer itself is worth seeing.
            if (requestPermission == null) log("Gesture: Meta AI reports camera access as $status")
          }
          .onFailure { error, _ -> log("Camera permission check: ${error.description}") }
      if (!granted && requestPermission != null) {
        granted = requestPermission(Permission.CAMERA) == PermissionStatus.Granted
      }
      if (!_state.value.running) return@launch
      if (!granted) {
        if (requestPermission == null) MediaWatch.beep(starting = false)
        fail(
            if (requestPermission == null) {
              "No standing camera access. Start once from the app and pick Always allow in Meta AI."
            } else {
              "Meta AI did not grant access to the glasses camera"
            },
        )
        shutdown()
        return@launch
      }
      try {
        if (!serviceStarted) KeepAliveService.start(app)
        serviceStarted = true
      } catch (e: Exception) {
        log("Could not start background mode: ${e.message}")
      }
      openSession()
    }
  }

  fun stop() {
    if (!_state.value.running) return
    log("Stopped")
    shutdown()
  }

  private fun openSession(retrying: Boolean = false) {
    Wearables.createSession(selector)
        .fold(
            onSuccess = { created ->
              session = created
              // Subscribe before start() so no transition is missed.
              sessionJobs +=
                  scope.launch { created.state.collect { onSessionState(created, it) } }
              sessionJobs +=
                  scope.launch {
                    created.errors.collect { error ->
                      log("Session error: ${error.description}")
                      update { it.copy(error = "Glasses: ${error.description}") }
                    }
                  }
              created.start()
              // A session that never starts used to leave the app stuck until it was killed.
              if (!retrying) {
                startWatchJob?.cancel()
                startWatchJob =
                    scope.launch {
                      delay(SESSION_START_TIMEOUT_MS)
                      if (_state.value.running && session === created && !sessionStarted) {
                        reconnect("The glasses did not answer, trying again")
                      }
                    }
              }
            },
            onFailure = { error, _ ->
              if (retrying) {
                log("Could not open a session with the glasses: ${error.description}")
              } else {
                fail("Could not open a session with the glasses: ${error.description}")
                shutdown()
              }
            },
        )
  }

  private fun onSessionState(current: DeviceSession, value: DeviceSessionState) {
    if (session !== current) return
    update { it.copy(sessionState = value.toString()) }
    when (value) {
      DeviceSessionState.STARTED -> {
        if (_state.value.phase == Phase.PAUSED) {
          log("The glasses resumed the session (video ${_state.value.streamState})")
        }
        sessionStarted = true
        startWatchJob?.cancel()
        startWatchJob = null
        inputsRetries = 0
        startInputs(current)
        if (camera == null && cameraOnDemand()) {
          // The camera opens with the wake phrase, so the capture button is free meanwhile.
          if (!voiceActive) startVoice()
        } else if (camera == null) {
          attachCamera(current)
        } else {
          resumeIfReady()
          // Glasses back on after a pause: the video may not come back by itself, and the voice
          // should not wait for it forever.
          if (!voiceActive) {
            val streamState = _state.value.streamState
            if (streamState == StreamState.STOPPED.toString() ||
                streamState == StreamState.CLOSED.toString()) {
              stream?.start()?.onFailure { error, _ ->
                log("Video stream did not restart: ${error.description}")
              }
            }
            sessionJobs +=
                scope.launch {
                  delay(RESUME_WITHOUT_VIDEO_MS)
                  // The session is back: carry on even if the video stays paused or stopped,
                  // which happens and used to leave the voice paused for good.
                  if (_state.value.running && sessionStarted && !voiceActive && !streaming) {
                    log(
                        "Glasses back without video (${_state.value.streamState}), " +
                            "continuing without it")
                    startVoice()
                  }
                }
          }
        }
      }
      DeviceSessionState.PAUSED -> {
        sessionStarted = false
        stopInputs()
        pauseVoice("The glasses paused the session")
      }
      DeviceSessionState.STOPPED -> {
        // Taken off for a while, out of range or a Bluetooth hiccup: wait for them and reopen,
        // instead of stopping and leaving it to the phone.
        if (_state.value.running) {
          reconnect("The glasses ended the session, reconnecting when they are back")
        }
      }
      else -> Unit
    }
  }

  private fun attachCamera(current: DeviceSession) {
    current
        .addCamera(StreamConfiguration(videoQuality = VideoQuality.HIGH, frameRate = 7))
        .fold(
            onSuccess = { added ->
              camera = added
              val video = added.stream
              stream = video
              cameraJobs +=
                  scope.launch(Dispatchers.Default) {
                    video.videoStream.collect { frame -> Frames.offer(frame) }
                  }
              cameraJobs += scope.launch { video.state.collect { onStreamState(it) } }
              cameraJobs +=
                  scope.launch {
                    video.errorStream.collect { error ->
                      log("Video stream error: ${error.description}")
                    }
                  }
              video.start().onFailure { error, _ ->
                log("Video stream did not start: ${error.description}")
              }
              // Voice still works if the picture never arrives; say so and carry on without it.
              cameraJobs +=
                  scope.launch {
                    delay(STREAM_WAIT_MS)
                    if (_state.value.running && !streaming && !voiceActive) {
                      log("No video from the glasses after 10 seconds, continuing without it")
                      startVoice()
                    }
                  }
            },
            onFailure = { error, _ ->
              if (voiceActive) {
                // Opened on demand: the conversation goes on without a picture.
                log("Glasses camera unavailable: ${error.description}")
              } else {
                fail("Glasses camera unavailable: ${error.description}")
                shutdown()
              }
            },
        )
  }

  /**
   * Live voice with the wake phrase only needs the camera during a conversation. While an app
   * holds it, the capture button on the glasses does nothing.
   */
  private fun cameraOnDemand(): Boolean = _state.value.liveMode && useOfflineWake()

  /** Opens the camera if it was let go. Main thread only. */
  private fun openCamera() {
    val current = session ?: return
    if (camera != null || !sessionStarted || !_state.value.running) return
    Frames.reset()
    log("Opening the glasses camera")
    attachCamera(current)
  }

  /** Detaches the camera and keeps the session. Main thread only. */
  private fun releaseCamera() {
    val held = camera ?: return
    // First, so the stream closing is not taken for a tap that pauses the conversation.
    cameraJobs.forEach { it.cancel() }
    cameraJobs.clear()
    camera = null
    stream = null
    streaming = false
    runCatching { held.stop() }
    session?.removeCamera()?.onFailure { error, _ ->
      log("Could not detach the camera: ${error.description}")
    }
    Frames.reset()
    update { it.copy(streamState = "—") }
    log("Glasses camera released")
  }

  /** Before a picture: opens the camera if needed and waits for its first frame. */
  private suspend fun awaitCamera() {
    val opening =
        withContext(Dispatchers.Main) {
          val wasOff = camera == null
          openCamera()
          camera != null && (wasOff || cameraOnDemand())
        }
    if (!opening) return
    withTimeoutOrNull(CAMERA_OPEN_WAIT_MS) {
      while (!streaming || Frames.count == 0L) delay(100)
    } ?: log("The glasses camera did not open in ${CAMERA_OPEN_WAIT_MS / 1000} s")
  }

  private fun onStreamState(value: StreamState) {
    val before = _state.value.streamState
    update { it.copy(streamState = value.toString()) }
    // Kept in the log to tell apart a tap that paused the video from one that paused the session.
    if (before != value.toString() && before != "—" && value != StreamState.STREAMING) {
      log("Glasses video ${value.toString().lowercase()}")
    }
    when (value) {
      StreamState.STREAMING -> {
        streaming = true
        resumeIfReady()
      }
      // A single tap on the temple pauses the stream and a second one resumes it; the
      // conversation follows, which makes the tap a hands-free pause button.
      StreamState.PAUSED -> {
        // A camera opening in the middle of a conversation may pass through here: not a tap.
        val tapped = streaming || !cameraOnDemand()
        streaming = false
        if (tapped) onVideoPausedByTap()
      }
      StreamState.STOPPED,
      StreamState.CLOSED -> streaming = false
      else -> Unit
    }
  }

  /** With gestures on, a double tap may pause the video on its way: that is not a pause. */
  private fun onVideoPausedByTap() {
    val pause = { pauseVoice("Paused. Tap the temple to continue") }
    if (inputs == null) {
      pause()
      return
    }
    cameraJobs +=
        scope.launch {
          delay(TAP_SETTLE_MS)
          if (streaming) return@launch
          if (SystemClock.elapsedRealtime() - lastDoubleTapAt > TAP_NEAR_MS + TAP_SETTLE_MS) {
            pause()
            return@launch
          }
          log("The double tap paused the video, the conversation goes on")
          if (cameraOnDemand()) {
            releaseCamera()
            openCamera()
          }
        }
  }

  // ---- gestures on the temple ----

  /** Asks the glasses to send the touches on the temple here. Main thread only. */
  private fun startInputs(current: DeviceSession, delayMs: Long = INPUTS_START_DELAY_MS) {
    if (!_state.value.gestures) return
    stopInputs()
    inputsJob =
        scope.launch {
          delay(delayMs)
          if (session !== current || !sessionStarted || !_state.value.gestures) return@launch
          current
              .addInputs(
                  // Only the temple: the capture button keeps taking photos.
                  InputsConfiguration(sources = setOf(InputSource.CAPTOUCH), consumeBack = false))
              .onSuccess { added ->
                inputs = added
                var wasActive = false
                launch {
                  added.state.collect { value ->
                    if (value == InputsState.ACTIVE) {
                      wasActive = true
                      inputsActiveAt = SystemClock.elapsedRealtime()
                      log("Gestures ready: double tap = ${_state.value.gestureAction.label}")
                    } else if (value == InputsState.INACTIVE && wasActive) {
                      // Also its state at birth, hence wasActive. A photo can bring it down.
                      if (SystemClock.elapsedRealtime() - inputsActiveAt >= INPUTS_STABLE_MS) {
                        inputsRetries = 0
                      }
                      retryInputs(current, "The glasses stopped sending gestures")
                    }
                  }
                }
                launch {
                  added.errors.collect { error ->
                    error?.let { log("Gestures error: ${it.description}") }
                  }
                }
                launch { added.events.collect { onInput(it) } }
              }
              .onFailure { error, _ ->
                val why = "Gestures unavailable: ${error.description}"
                if (error.toString().contains("PERMISSION", ignoreCase = true)) {
                  log("$why. Check Developer Mode in Meta AI")
                } else retryInputs(current, why)
              }
        }
  }

  private fun retryInputs(current: DeviceSession, reason: String) {
    if (session !== current || !sessionStarted) return
    if (inputsRetries >= INPUTS_MAX_RETRIES) {
      log("$reason, not trying again until the next start")
      stopInputs()
      return
    }
    inputsRetries += 1
    log("$reason, trying again (${inputsRetries})")
    startInputs(current, INPUTS_RETRY_DELAY_MS)
  }

  /** One that ended keeps its place in the session until it is removed. */
  private fun stopInputs() {
    inputsJob?.cancel()
    inputsJob = null
    if (inputs == null) return
    inputs = null
    runCatching { session?.removeInputs() }
        .onFailure { log("Could not detach the gestures: ${it.message}") }
  }

  /** Every gesture goes to the log, to learn what each pair of glasses sends. */
  private fun onInput(event: InputEvent) {
    val now = SystemClock.elapsedRealtime()
    // A drag is a stream of positions: one line per second is enough.
    val quiet = event is InputEvent.Drag && now - lastDragLogAt < 1000
    if (event is InputEvent.Drag && !quiet) lastDragLogAt = now
    if (!quiet) log("Gesture received: ${event.toString().take(120)}")
    inputsRetries = 0
    if (event is InputEvent.Select) onDoubleTap(now)
  }

  private fun onDoubleTap(now: Long) {
    val since = now - lastDoubleTapAt
    lastDoubleTapAt = now
    val s = _state.value
    val busy = liveTools.isNotEmpty() || turnJob?.isActive == true
    val move =
        if (!voiceActive || s.enrollingVoice) Gestures.Move.IGNORE
        else Gestures.decide(s.phase, busy, since)
    when (move) {
      Gestures.Move.IGNORE -> log("Double tap ignored (${s.phase.label.lowercase()})")
      Gestures.Move.CUT -> {
        log("Double tap: stopping the answer")
        if (s.liveMode) cutLive() else cutTurn()
      }
      Gestures.Move.ACT -> {
        log("Double tap: ${s.gestureAction.label}")
        val request = Gestures.request(s.gestureAction, s.gesturePhrase, speechLanguage())
        if (s.liveMode) gestureLive(request) else gestureTurn(request)
      }
    }
  }

  private fun cutLive() {
    markLive()
    if (liveAsking.isNotEmpty()) {
      live?.cutVoice(restOfAnswer = false)
      stopLiveAsk("Double tap")
      return
    }
    val looks = liveTools.toMap()
    if (looks.isEmpty()) {
      live?.cutVoice(restOfAnswer = true)
    } else {
      live?.cutVoice(restOfAnswer = false)
      looks.forEach { (id, job) ->
        job.cancel()
        liveTools.remove(id)
        live?.sendToolResponse(
            id, "look", "The user cancelled this. Say only \"Vale\" and wait. Do not look again.")
      }
    }
    update { it.copy(phase = Phase.LISTENING) }
  }

  private fun cutTurn() {
    turnJob?.cancel()
    tts?.stop()
    AudioRouter.setThinking(false)
    lastActivityAt = SystemClock.elapsedRealtime()
    update { it.copy(phase = Phase.LISTENING, partial = "") }
    turnJob =
        scope.launch {
          delay(MIC_HANDOVER_MS)
          listen()
        }
  }

  /** [request] null: just listen, as after the wake phrase. */
  private fun gestureLive(request: String?) {
    val key = SecureStore.get(app, GEMINI_KEY) ?: return
    val current = live
    if (request == null) {
      if (current == null) {
        openLive(key)
        openCamera()
      } else {
        markLive()
        beep()
      }
      return
    }
    beep()
    liveAsksSinceUser = 0
    val note = Gestures.liveNote(request, hasLook = _state.value.clawMode)
    if (current == null) {
      noteForClosedLive(note)
      openCamera()
    } else {
      markLive()
      current.sendNote(note)
    }
  }

  private fun gestureTurn(request: String?) {
    followUpJob?.cancel()
    followUpJob = null
    wakeJob?.cancel()
    wakeJob = null
    stt?.cancel()
    replyTarget = null
    replyDraft = null
    lastActivityAt = SystemClock.elapsedRealtime()
    if (request != null) beep()
    turnJob =
        scope.launch {
          delay(MIC_HANDOVER_MS)
          when {
            request == null -> listenFollowUp(force = true)
            _state.value.clawMode && !PhotoCommand.matches(request) -> runClawTurn(request, look = true)
            else -> runTurn(request)
          }
        }
  }

  private fun resumeIfReady() {
    if (_state.value.running && sessionStarted && streaming && !voiceActive) startVoice()
  }

  private fun shutdown() {
    reconnectJob?.cancel()
    reconnectJob = null
    startWatchJob?.cancel()
    startWatchJob = null
    audioLost = false
    voiceActive = false
    idleJob?.cancel()
    idleJob = null
    turnJob?.cancel()
    turnJob = null
    wakeJob?.cancel()
    wakeJob = null
    offlineWakeBroken = false
    stt?.destroy()
    stt = null
    tts?.stop()
    cancelLiveTools()
    liveSilenceJob?.cancel()
    liveSilenceJob = null
    liveWaking = false
    liveBeepOnReady = false
    pendingLiveNotes.clear()
    live?.stop()
    live = null
    liveHandle = null
    liveAttempt = 0
    liveDrops = 0
    liveTurnDone = true
    AudioRouter.disable(app)
    stopInputs()
    sessionJobs.forEach { it.cancel() }
    sessionJobs.clear()
    cameraJobs.forEach { it.cancel() }
    cameraJobs.clear()
    runCatching { camera?.stop() }
    runCatching { session?.stop() }
    camera = null
    stream = null
    session = null
    sessionStarted = false
    streaming = false
    history.clear()
    Frames.reset()
    // In standby the service stays up, waiting for the next gesture.
    if (serviceStarted && !_state.value.standby && !_state.value.resting) {
      KeepAliveService.stop(app)
      serviceStarted = false
    }
    update {
      it.copy(
          running = false,
          phase = Phase.IDLE,
          partial = "",
          sessionState = "—",
          streamState = "—",
      )
    }
  }

  /** Closes the session and pauses the voice, but keeps the conversation on so it can reconnect. */
  private fun teardownSession() {
    pauseVoice("Glasses disconnected")
    stopInputs()
    startWatchJob?.cancel()
    startWatchJob = null
    sessionJobs.forEach { it.cancel() }
    sessionJobs.clear()
    cameraJobs.forEach { it.cancel() }
    cameraJobs.clear()
    runCatching { camera?.stop() }
    runCatching { session?.stop() }
    camera = null
    stream = null
    session = null
    sessionStarted = false
    streaming = false
    Frames.reset()
  }

  /**
   * Waits for the glasses to be connected again and reopens the session, with growing pauses
   * between attempts. Gives up after [RECONNECT_GIVE_UP_MS]; Stop ends it at any time.
   */
  private fun reconnect(reason: String) {
    teardownSession()
    if (reconnectJob?.isActive == true) return
    log(reason)
    update { it.copy(phase = Phase.CONNECTING, sessionState = "—", streamState = "—") }
    reconnectJob =
        scope.launch {
          val giveUpAt = SystemClock.elapsedRealtime() + RECONNECT_GIVE_UP_MS
          var attempt = 0
          while (_state.value.running) {
            val left = giveUpAt - SystemClock.elapsedRealtime()
            if (left <= 0) break
            withTimeoutOrNull(left) { _state.first { it.hasActiveDevice || !it.running } }
            if (!_state.value.running) return@launch
            if (!_state.value.hasActiveDevice) break
            // Give the glasses a moment to settle after they connect.
            delay(if (attempt == 0) 1500L else minOf(30_000L, 3000L * attempt))
            if (!_state.value.running) return@launch
            attempt++
            log("Reconnecting to the glasses (attempt $attempt)")
            openSession(retrying = true)
            withTimeoutOrNull(SESSION_START_TIMEOUT_MS) {
              while (_state.value.running && session != null && !sessionStarted) delay(200)
            }
            if (!_state.value.running) return@launch
            if (sessionStarted) {
              log("Glasses reconnected")
              reconnectJob = null
              return@launch
            }
            log("The glasses did not answer, trying again")
            teardownSession()
            update { it.copy(phase = Phase.CONNECTING) }
          }
          if (_state.value.running) {
            reconnectJob = null
            fail("The glasses did not come back, conversation stopped")
            shutdown()
          }
        }
  }

  /**
   * Follows the glasses' audio link. When it drops (glasses off, out of range) the voice pauses
   * and the route is released; when they are back it starts again on its own.
   */
  private fun watchAudioDevices() {
    if (audioWatchRegistered) return
    val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val callback =
        object : AudioDeviceCallback() {
          override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (voiceActive && AudioRouter.routeLost(app)) {
              audioLost = true
              pauseVoice("The glasses audio link dropped, waiting for it to come back")
            }
          }

          override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (!audioLost || !_state.value.running) return
            scope.launch {
              // The hands-free link takes a moment to be usable after it appears.
              delay(1500)
              if (audioLost && _state.value.running && sessionStarted && !voiceActive &&
                  AudioRouter.glassesAvailable(app)) {
                audioLost = false
                log("Glasses audio back")
                startVoice()
              }
            }
          }
        }
    runCatching { audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper())) }
        .onSuccess { audioWatchRegistered = true }
        .onFailure { log("Could not watch audio devices: ${it.message}") }
  }

  // ---- conversation: voice side ----

  private fun startVoice() {
    if (voiceActive) return
    voiceActive = true
    audioLost = false
    // Live voice: Gemini hears and speaks; with the agent on, it passes it the questions.
    if (_state.value.liveMode) {
      startLive()
      return
    }
    lastActivityAt = SystemClock.elapsedRealtime()
    if (_state.value.clawMode) watchIdle()
    scope.launch {
      val settings = _state.value
      val routed = settings.glassesMic && AudioRouter.enable(app)
      if (settings.glassesMic && !routed) {
        val seen = AudioRouter.lastCandidates
        val why = if (seen.size > 1) " (headsets: ${seen.joinToString()}; none looks like the glasses)" else ""
        log("Glasses microphone unavailable over Bluetooth, using the phone microphone$why")
      } else if (routed) {
        val name = AudioRouter.routedName.ifBlank { "the Bluetooth headset" }
        log("Call audio on $name")
      }
      if (!voiceActive) return@launch

      prepareSpeech(settings, routed)

      val recognizer = stt ?: Stt(app, sttCallbacks).also { stt = it }
      if (!recognizer.isAvailable()) {
        fail("This phone has no speech recognition service")
        shutdown()
        return@launch
      }
      // Said every time it comes back (screen, notification, temple gesture), so you know it
      // is listening without looking at the phone.
      if (settings.clawMode && voiceActive) {
        tts?.speak(activePhrase())
        awaitSpeechEnd()
      }
      if (voiceActive) listen()
    }
  }

  private fun watchIdle() {
    idleJob?.cancel()
    idleJob =
        scope.launch {
          while (voiceActive) {
            delay(5000)
            val busy = turnJob?.isActive == true || tts?.isSpeaking == true
            if (busy || !_state.value.idleRest) lastActivityAt = SystemClock.elapsedRealtime()
            if (!busy && _state.value.idleRest && SystemClock.elapsedRealtime() - lastActivityAt >= CLAW_IDLE_REST_MS) {
              // The glasses keep "Hey Meta" off while any app holds a camera session, so resting
              // closes the session too, not just the microphone.
              log("Resting after ${CLAW_IDLE_REST_MS / 60000} min without questions: the glasses " +
                  "are free for Hey Meta. Tap Listen to continue.")
              update { it.copy(resting = true) }
              MediaWatch.beep(starting = false)
              idleJob = null
              shutdown()
              return@launch
            }
          }
        }
  }

  /** MetaClaw: back from resting, from the screen, the notification or a standby gesture. */
  fun resumeListening(requestPermission: (suspend (Permission) -> PermissionStatus)? = null) {
    if (_state.value.running) return
    log("Listening again")
    start(requestPermission)
  }

  /** Leaves the resting state for good: no Listen button, no background service. */
  fun endRest() {
    if (!_state.value.resting) return
    update { it.copy(resting = false) }
    if (!_state.value.running && serviceStarted && !_state.value.standby) {
      KeepAliveService.stop(app)
      serviceStarted = false
    }
    log("Rest ended")
  }

  private fun pauseVoice(reason: String) {
    if (!voiceActive) return
    voiceActive = false
    idleJob?.cancel()
    idleJob = null
    turnJob?.cancel()
    turnJob = null
    wakeJob?.cancel()
    wakeJob = null
    clearMessages()
    stt?.cancel()
    tts?.stop()
    // The live session is closed too; its handle lets the next one pick the conversation up.
    cancelLiveTools()
    liveSilenceJob?.cancel()
    liveSilenceJob = null
    liveWaking = false
    liveBeepOnReady = false
    pendingLiveNotes.clear()
    live?.stop()
    live = null
    liveAttempt = 0
    // Free the hands-free link so music can play through the glasses while paused.
    AudioRouter.disable(app)
    log(reason)
    update { it.copy(phase = Phase.PAUSED, partial = "") }
  }

  private fun listen() {
    if (!voiceActive) return
    followUpJob?.cancel()
    followUpJob = null
    wokeOffline = false
    replyTarget = null
    replyDraft = null
    if (readNextMessage()) return
    if (useOfflineWake()) {
      listenForWake()
      return
    }
    startRecognizer()
  }

  private fun useOfflineWake(): Boolean {
    val s = _state.value
    return s.clawMode && s.offlineWake && s.offlineWakeAvailable && !offlineWakeBroken &&
        wakePhrases(s.wakeWord).isNotEmpty()
  }

  /**
   * Waits for "hey Claw" / "oye Claw" on the phone, without sending audio anywhere, then beeps and
   * lets speech recognition take the question.
   */
  private fun listenForWake() {
    if (wakeJob?.isActive == true) return
    update { it.copy(phase = Phase.LISTENING, partial = "") }
    val listener = hotword ?: Hotword(app).also { hotword = it }
    val input = AudioRouter.inputDevice(app)
    log("Waiting for the wake phrase on the ${if (input != null) "glasses" else "phone"} microphone")
    wakeJob =
        scope.launch {
          val heard =
              try {
                listener.await(input, { log("Wake model heard: $it") }, voiceCheck())
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                offlineWakeBroken = true
                log("Offline wake phrase failed (${e.message}), using speech recognition")
                if (voiceActive) startRecognizer()
                return@launch
              }
          if (!voiceActive || heard.isEmpty()) return@launch
          log("Wake phrase heard on the phone")
          beep()
          wokeOffline = true
          startRecognizer()
        }
  }

  /**
   * After an answer: speech recognition straight away, no wake phrase, for [CLAW_FOLLOW_UP_MS].
   * If nothing is said by then it goes back to waiting for "oye Claw".
   */
  private fun listenFollowUp(force: Boolean = false) {
    if (!voiceActive) return
    if (!force && (!_state.value.followUp || wakePhrases(_state.value.wakeWord).isEmpty())) {
      listen()
      return
    }
    log("Listening for a follow-up for ${CLAW_FOLLOW_UP_MS / 1000} s, no wake phrase needed")
    wokeOffline = true
    beep()
    startRecognizer()
    followUpJob?.cancel()
    followUpJob =
        scope.launch {
          delay(CLAW_FOLLOW_UP_MS)
          followUpJob = null
          // Still nothing heard: close the window unless you are halfway through a sentence.
          if (voiceActive && turnJob?.isActive != true && _state.value.partial.isBlank()) {
            stt?.cancel()
            if (replyDraft != null) {
              replyDraft = null
              log("Reply not sent: no yes heard")
              turnJob = scope.launch {
                tts?.speak(if (spanish()) "No lo envío." else "Not sent.")
                awaitSpeechEnd()
                listen()
              }
            } else listen()
          }
        }
  }

  private fun spanish(): Boolean = speechLanguage().startsWith("es", ignoreCase = true)

  // ---- messages read aloud ----

  /** Cheap check for the notification listener, before it looks inside a notification. */
  fun wantsMessages(): Boolean {
    val s = _state.value
    return voiceActive && s.clawMode && s.readMessages
  }

  /** From the notification listener, on the main thread. */
  fun onIncomingMessage(m: IncomingMessage) {
    val s = _state.value
    if (!wantsMessages()) return
    val filter = MessageRule.Filter(s.messageApps, s.messageGroups, MessageRule.parseMuted(s.messageMuted))
    if (!MessageRule.shouldRead(m.pkg, m.sender, m.group, filter)) return
    if (System.currentTimeMillis() - m.postedAt > MESSAGE_FRESH_MS) return
    // Apps post the same message again when the notification is updated.
    val id = m.key + "\u0000" + m.text
    if (id in messagesSeen) return
    messagesSeen.addLast(id)
    while (messagesSeen.size > 50) messagesSeen.removeFirst()
    // Only in the glasses: private messages are never read through the phone speaker.
    if (!AudioRouter.isRouted) {
      log("Message from ${m.app} not read: the voice is not on the glasses")
      return
    }
    val nm = app.getSystemService(NotificationManager::class.java)
    if (nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL) {
      log("Message from ${m.app} not read: Do Not Disturb is on")
      return
    }
    val am = app.getSystemService(AudioManager::class.java)
    if (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_RINGTONE) return
    if (live != null || liveWaking) {
      // Live voice: Gemini reads it out, between turns, opening first if it was closed.
      val spoken = MessageRule.spoken(m.app, m.sender, m.group, if (s.messageText) m.text else null, spanish())
      val note = "A message just arrived on the phone. Read this to the user, word for word, and nothing else: $spoken"
      val session = live
      if (session != null && _state.value.phase != Phase.CONNECTING) session.sendNote(note)
      else noteForClosedLive(note)
      log("Message from ${m.app} read through Live")
      return
    }
    messageQueue.addLast(m)
    while (messageQueue.size > MAX_QUEUED_MESSAGES) messageQueue.removeFirst()
    log("Message from ${m.app} queued")
    // Read now if it is only waiting for the wake phrase; otherwise after the current answer.
    val idle = turnJob?.isActive != true && followUpJob?.isActive != true &&
        tts?.isSpeaking != true && replyDraft == null && !wokeOffline &&
        _state.value.partial.isBlank()
    if (idle && _state.value.phase == Phase.LISTENING) {
      wakeJob?.cancel()
      wakeJob = null
      readNextMessage()
    }
  }

  /**
   * Starts reading the oldest queued message. False when there is none to read. Called only when
   * nothing else is going on: from [listen], usually at the very end of the previous turn.
   */
  private fun readNextMessage(): Boolean {
    if (!voiceActive) return false
    val m = messageQueue.removeFirstOrNull() ?: return false
    val s = _state.value
    stt?.cancel()
    lastActivityAt = SystemClock.elapsedRealtime()
    turnJob =
        scope.launch {
          update { it.copy(phase = Phase.SPEAKING, partial = "") }
          tts?.speak(MessageRule.spoken(m.app, m.sender, m.group, if (s.messageText) m.text else null, spanish()))
          awaitSpeechEnd()
          log("Read a message from ${m.app}")
          if (s.messageReply && m.reply != null && messageQueue.isEmpty()) {
            replyTarget = m
            listenFollowUp(force = true)
          } else listen()
        }
    return true
  }

  private suspend fun draftReply(m: IncomingMessage, text: String) {
    replyDraft = m to text
    update { it.copy(phase = Phase.SPEAKING, question = text, answer = "", partial = "") }
    tts?.speak(if (spanish()) "¿Envío a ${m.sender}: $text?" else "Send to ${m.sender}: $text?")
    awaitSpeechEnd()
    listenFollowUp(force = true)
  }

  private suspend fun confirmReply(m: IncomingMessage, text: String, heard: String) {
    val yes = MessageRule.answer(heard) == true
    val said =
        if (!yes) {
          log("Reply to ${m.app} cancelled")
          if (spanish()) "Vale, no lo envío." else "OK, not sent."
        } else if (m.sendReply(app, text)) {
          log("Reply sent through ${m.app}")
          if (spanish()) "Enviado." else "Sent."
        } else {
          log("Reply to ${m.app} failed: the notification is gone")
          if (spanish()) "No he podido enviarlo, la notificación ya no está." else "Could not send it."
        }
    tts?.speak(said)
    awaitSpeechEnd()
    listen()
  }

  private fun clearMessages() {
    messageQueue.clear()
    replyTarget = null
    replyDraft = null
  }

  /** The phone's text-to-speech, ready in the user's language on the current audio path. */
  private suspend fun prepareSpeech(settings: UiState, routed: Boolean) {
    val speech = tts ?: Tts(app) { ok -> if (!ok) log("Text-to-speech failed to start") }.also { tts = it }
    withTimeoutOrNull(3000) { while (!speech.ready) delay(50) }
    if (!speech.configure(speechLanguage(), routed)) {
      log("The phone has no text-to-speech voice for ${speechLanguage()}")
    }
    if (settings.maleVoice) {
      val chosen = speech.preferMaleVoice(speechLanguage())
      if (chosen != null) log("Voice: $chosen")
      else log("No male voice found. Available: ${speech.voiceNames(speechLanguage()).joinToString()}")
    }
  }

  private fun activePhrase(): String =
      if (speechLanguage().startsWith("es", ignoreCase = true)) "MetaClaw activo."
      else "MetaClaw is on."

  /** A short pip so you know it is listening for the question. */
  private fun beep() {
    runCatching {
      val stream =
          if (AudioRouter.isRouted) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
      val tone = ToneGenerator(stream, 80)
      tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
      scope.launch {
        delay(400)
        tone.release()
      }
    }
  }

  private fun startRecognizer() {
    if (!voiceActive) return
    update { it.copy(phase = Phase.LISTENING, partial = "") }
    try {
      stt?.start(speechLanguage())
    } catch (e: Exception) {
      log("Speech recognition did not start: ${e.message}")
      listenAfter(1000)
    }
  }

  private fun speechLanguage(): String =
      _state.value.language.ifBlank { Locale.getDefault().toLanguageTag() }

  private fun listenAfter(delayMs: Long) {
    scope.launch {
      delay(delayMs)
      if (voiceActive && turnJob?.isActive != true && wakeJob?.isActive != true) listen()
    }
  }

  private val sttCallbacks =
      object : Stt.Callbacks {
        override fun onSpeechStart() {}

        override fun onPartial(text: String) {
          update { it.copy(partial = text) }
        }

        override fun onFinal(text: String) {
          errorStreak = 0
          onUtterance(text)
        }

        override fun onError(code: Int) {
          when (code) {
            // Nobody spoke: just listen again.
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                if (followUpJob?.isActive == true) {
                  // Still inside the follow-up window: keep listening without the wake phrase.
                  scope.launch {
                    delay(150)
                    if (voiceActive && followUpJob?.isActive == true) startRecognizer()
                  }
                } else listenAfter(150)
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
              stt?.cancel()
              listenAfter(500)
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
              fail("No access to the microphone")
              shutdown()
            }
            else -> {
              errorStreak += 1
              log("Speech recognition error $code")
              listenAfter(if (errorStreak > 5) 3000 else 800)
            }
          }
        }
      }

  private fun onUtterance(text: String) {
    followUpJob?.cancel()
    followUpJob = null
    val heard = text.trim()
    if (heard.isEmpty()) {
      listen()
      return
    }
    var question = heard
    val phrases = wakePhrases(_state.value.wakeWord)
    if (phrases.isNotEmpty()) {
      // With wake phrases set, everything that does not contain one of them is ignored.
      val normalized = normalizeWake(heard)
      val match =
          phrases
              .mapNotNull { p -> Regex("\\b" + Regex.escape(p) + "\\b").find(normalized) }
              .minByOrNull { it.range.first }
      // After an offline wake phrase the question comes on its own, without the phrase.
      if (match == null && !wokeOffline) {
        listen()
        return
      }
      if (match != null) {
        question =
            normalized.substring(match.range.last + 1).trim().trimStart(',', '.', '!', '?', ' ')
      }
      if (question.isEmpty()) {
        listen()
        return
      }
    }
    lastActivityAt = SystemClock.elapsedRealtime()
    replyDraft?.let { (message, text) ->
      replyDraft = null
      turnJob = scope.launch { confirmReply(message, text, question) }
      return
    }
    replyTarget?.let { message ->
      replyTarget = null
      val text = MessageRule.replyText(question)
      if (text != null) {
        turnJob = scope.launch { draftReply(message, text) }
        return
      }
    }
    turnJob = scope.launch { runTurn(question) }
  }

  private suspend fun runTurn(question: String) {
    if (PhotoCommand.matches(question)) {
      runPhotoTurn(question)
      return
    }
    if (_state.value.clawMode) {
      runClawTurn(question)
      return
    }
    val startedAt = SystemClock.elapsedRealtime()
    update {
      it.copy(
          phase = Phase.THINKING,
          question = question,
          answer = "",
          partial = "",
          latencyMs = null,
          error = null,
      )
    }

    val jpeg = withContext(Dispatchers.Default) { acquireFrame() }
    val preview = withContext(Dispatchers.Default) { jpeg?.let { Frames.preview(it) } }
    update { it.copy(frame = preview, frameInfo = Frames.info) }
    if (jpeg == null) log("No frame from the glasses, answering without a picture")

    val answer = StringBuilder()
    val chunker = SentenceChunker()
    var spoke = false
    fun say(sentence: String) {
      val clean = cleanForSpeech(sentence)
      if (clean.isEmpty()) return
      if (!spoke) {
        spoke = true
        val latency = SystemClock.elapsedRealtime() - startedAt
        update { it.copy(phase = Phase.SPEAKING, latencyMs = latency) }
      }
      tts?.speak(clean)
    }

    try {
      val settings = _state.value
      var forceRefresh = false
      var effort: String? = "low"
      var tries = 0
      while (true) {
        tries += 1
        try {
          val token = ChatGptAuth.accessToken(app, forceRefresh)
          val body =
              Responses.buildBody(
                  model = settings.model,
                  instructions = instructions(jpeg != null),
                  history = history.toList(),
                  question = question,
                  jpeg = jpeg,
                  reasoningEffort = effort,
              )
          Responses.stream(token, body).collect { delta ->
            answer.append(delta)
            update { it.copy(answer = answer.toString()) }
            chunker.push(delta).forEach { say(it) }
          }
          break
        } catch (e: ApiException) {
          val canRetry = tries < 3 && answer.isEmpty()
          if (canRetry && e.status == 401) {
            forceRefresh = true
            continue
          }
          // Not every model takes a reasoning effort; ask again without it.
          val aboutReasoning = (e.message ?: "").contains("reasoning", ignoreCase = true)
          if (canRetry && e.status == 400 && effort != null && aboutReasoning) {
            effort = null
            continue
          }
          throw e
        }
      }
      chunker.flush()?.let { say(it) }

      val text = answer.toString().trim()
      if (text.isNotEmpty()) {
        history.addLast(Turn(question, text))
        while (history.size > MAX_HISTORY) history.removeFirst()
      }
      awaitSpeechEnd()
    } catch (e: CancellationException) {
      throw e
    } catch (e: AuthException) {
      fail(e.message ?: "Sign in to ChatGPT")
      update { it.copy(signedIn = ChatGptAuth.isSignedIn(app)) }
      shutdown()
      return
    } catch (e: Exception) {
      val limit = e is ApiException && e.status == 429
      fail(
          if (limit) "ChatGPT plan limit reached. See chatgpt.com/settings/usage"
          else "ChatGPT request failed: ${e.message}",
      )
      tts?.speak(spokenError(limit))
      awaitSpeechEnd()
    }
    listen()
  }

  /** Comma-separated wake phrases from settings, lower case, sound-alikes folded. */
  private fun wakePhrases(raw: String): List<String> =
      raw.split(',').map { normalizeWake(it).trim() }.filter { it.isNotEmpty() }

  /**
   * Speech recognition in Spanish rarely writes "Claw": it hears "clo", "clau", "claus"... and
   * "hey" comes back as "ey" or "hei". Folding those before matching makes "hey Claw" and
   * "oye Claw" work without an offline hotword model. Only the wake word itself is folded.
   */
  private fun normalizeWake(text: String): String =
      text.lowercase()
          .replace(Regex("[,¡!¿?.]"), " ")
          .replace(Regex("\\s+"), " ")
          .replace(Regex("\\b(cl[oó]|cl[aá]u[sx]?|cl[aá]o|kl[aá]u[sx]?|klaw|cl[aá]w|clow)\\b"), "claw")
          .replace(Regex("\\b(ey|ei|hei|hej|eh|hay) claw\\b"), "hey claw")
          .replace(Regex("\\b(oie|olle|oiga|oi) claw\\b"), "oye claw")
          .trim()

  /** MetaClaw: one question to the bridge, the whole answer spoken when it arrives. */
  private suspend fun runClawTurn(question: String, look: Boolean = false) {
    val startedAt = SystemClock.elapsedRealtime()
    update {
      it.copy(
          phase = Phase.THINKING,
          question = question,
          answer = "",
          partial = "",
          latencyMs = null,
          error = null,
      )
    }
    val jpeg = if (look || wantsPicture(question)) withContext(Dispatchers.Default) { acquireFrame() } else null
    if (jpeg != null) {
      val preview = withContext(Dispatchers.Default) { Frames.preview(jpeg) }
      update { it.copy(frame = preview, frameInfo = Frames.info) }
    }
    val settings = _state.value
    val token = SecureStore.get(app, CLAW_TOKEN)
    if (token == null) {
      fail("No bridge token")
      shutdown()
      return
    }
    val filler =
        scope.launch {
          try {
            delay(CLAW_FILLER_MS)
            tts?.speak(fillerPhrase(fillerCount++))
            awaitSpeechEnd()
            AudioRouter.setThinking(true)
            delay(CLAW_SLOW_NOTICE_MS - CLAW_FILLER_MS)
            AudioRouter.setThinking(false)
            tts?.speak(slowNoticePhrase())
            awaitSpeechEnd()
            AudioRouter.setThinking(true)
            awaitCancellation()
          } finally {
            AudioRouter.setThinking(false)
          }
        }
    try {
      val where = if (settings.shareLocation) PhoneLocation.current(app) else null
      val answer = Claw.ask(settings.clawUrl, token, question, speechLanguage(), jpeg, where)
      filler.cancel()
      AudioRouter.setThinking(false)
      awaitSpeechEnd()
      val latency = SystemClock.elapsedRealtime() - startedAt
      update { it.copy(phase = Phase.SPEAKING, answer = answer, latencyMs = latency) }
      val chunker = SentenceChunker()
      chunker.push(answer).forEach { s -> cleanForSpeech(s).takeIf { it.isNotEmpty() }?.let { tts?.speak(it) } }
      chunker.flush()?.let { s -> cleanForSpeech(s).takeIf { it.isNotEmpty() }?.let { tts?.speak(it) } }
      awaitSpeechEnd()
    } catch (e: CancellationException) {
      filler.cancel()
      AudioRouter.setThinking(false)
      throw e
    } catch (e: Exception) {
      filler.cancel()
      AudioRouter.setThinking(false)
      val unauthorized = e is ClawException && e.status == 401
      fail(if (unauthorized) "Bridge rejected the token" else "Bridge request failed: ${e.message}")
      tts?.speak(spokenError(false))
      awaitSpeechEnd()
    }
    listenFollowUp()
  }

  /**
   * Frames cost upload time, so in Claw mode one is only sent when the question is about what
   * is in front of the user, or always when photo mode is on.
   */
  private fun wantsPicture(question: String): Boolean {
    if (_state.value.photoMode) return true
    return VISUAL_CUES.containsMatchIn(question)
  }

  private val VISUAL_CUES =
      Regex(
          "\\b(mira|miro|mirando|ves|veo|esto|aquí|aqui|delante|lee|leer|léeme|leeme|traduce|" +
              "cartel|foto|look|see|this|read|translate|in front)\\b",
          RegexOption.IGNORE_CASE,
      )

  private var fillerCount = 0

  /** Varied so the same words are not heard before every answer. */
  private fun fillerPhrase(n: Int): String {
    val phrases =
        if (speechLanguage().startsWith("es", ignoreCase = true))
            listOf("Vale, voy a ver.", "Un momento.", "A ver.", "Déjame mirar.")
        else listOf("Okay, let me see.", "One moment.", "Let me check.", "Let me look.")
    return phrases[n % phrases.size]
  }

  private fun slowNoticePhrase(): String =
      if (speechLanguage().startsWith("es", ignoreCase = true)) "Está tardando, sigo con ello."
      else "This is taking a while, still on it."

  /** Spoken in the recognition language; the text-to-speech voice cannot read another one. */
  private fun spokenError(limit: Boolean): String {
    val russian = speechLanguage().startsWith("ru", ignoreCase = true)
    val spanish = speechLanguage().startsWith("es", ignoreCase = true)
    return when {
      limit && spanish -> "Límite alcanzado."
      spanish -> "Ha fallado la consulta."
      limit && russian -> "Лимит подписки исчерпан."
      limit -> "Plan limit reached."
      russian -> "Ошибка запроса."
      else -> "Request failed."
    }
  }

  /** Listening must not start while the answer is still playing, or it would hear itself. */
  private suspend fun awaitSpeechEnd() {
    val speech = tts ?: return
    delay(150)
    while (speech.isSpeaking) delay(100)
    delay(250)
  }

  /** Runs off the main thread. Video frames are instant; a photo is sharper but takes longer. */
  private suspend fun acquireFrame(): ByteArray? {
    awaitCamera()
    val photoFirst = _state.value.photoMode
    if (photoFirst) capturePhotoJpeg()?.let { return it }
    Frames.latestJpeg()?.let { return it }
    return if (photoFirst) null else capturePhotoJpeg()
  }

  /** "Oye Claw, haz una foto": a full-quality photo into the phone gallery, no agent involved. */
  private suspend fun runPhotoTurn(question: String) {
    update { it.copy(phase = Phase.THINKING, question = question, answer = "", partial = "", error = null) }
    val spanish = speechLanguage().startsWith("es", ignoreCase = true)
    val saved =
        withContext(Dispatchers.IO) {
          val photo = capturePhotoOriginal()
          val bytes = photo?.first ?: Frames.latestJpeg()
          val mime = photo?.second ?: "image/jpeg"
          if (photo == null && bytes != null) log("Photo: camera photo failed, saving a video frame")
          bytes?.let { b -> savePhoto(b, mime)?.let { b } }
        }
    if (saved != null) {
      beep()
      val preview = withContext(Dispatchers.Default) { Frames.preview(saved) }
      val text = if (spanish) "Foto hecha." else "Photo taken."
      update { it.copy(frame = preview ?: it.frame, answer = text) }
      tts?.speak(text)
    } else {
      val text = if (spanish) "No he podido hacer la foto." else "Could not take the photo."
      fail("Photo: nothing saved")
      tts?.speak(text)
    }
    awaitSpeechEnd()
    lastActivityAt = SystemClock.elapsedRealtime()
    listenFollowUp()
  }

  /** The photo as the glasses send it, not scaled down: bytes and MIME type. */
  private suspend fun capturePhotoOriginal(): Pair<ByteArray, String>? {
    val video = stream ?: return null
    if (!streaming) return null
    var result: Pair<ByteArray, String>? = null
    withTimeoutOrNull(SAVE_PHOTO_TIMEOUT_MS) {
      video
          .capturePhoto()
          .onSuccess { photo ->
            result =
                when (photo) {
                  is PhotoData.Bitmap -> {
                    val out = java.io.ByteArrayOutputStream()
                    photo.bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    out.toByteArray() to "image/jpeg"
                  }
                  is PhotoData.HEIC -> {
                    val source = photo.data.duplicate().apply { rewind() }
                    ByteArray(source.remaining()).also { source.get(it) } to "image/heic"
                  }
                }
          }
          .onFailure { error, _ -> log("Photo from the glasses: ${error.description}") }
    }
    return result
  }

  /** Pictures/MetaClaw through MediaStore: no storage permission needed on Android 10+. */
  private fun savePhoto(bytes: ByteArray, mime: String): android.net.Uri? {
    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
    val ext = if (mime == "image/heic") "heic" else "jpg"
    val values =
        android.content.ContentValues().apply {
          put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "MetaClaw_$stamp.$ext")
          put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
          put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MetaClaw")
          put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
        }
    val resolver = app.contentResolver
    val uri =
        runCatching {
              resolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            }
            .getOrNull() ?: return null
    return try {
      resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no output stream")
      values.clear()
      values.put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
      resolver.update(uri, values, null, null)
      log("Photo saved: Pictures/MetaClaw/MetaClaw_$stamp.$ext (${bytes.size / 1024} KB)")
      uri
    } catch (e: Exception) {
      runCatching { resolver.delete(uri, null, null) }
      log("Photo: could not save: ${e.message}")
      null
    }
  }

  private suspend fun capturePhotoJpeg(): ByteArray? {
    val video = stream ?: return null
    if (!streaming) return null
    var result: ByteArray? = null
    withTimeoutOrNull(PHOTO_TIMEOUT_MS) {
      video
          .capturePhoto()
          .onSuccess { photo ->
            result =
                when (photo) {
                  is PhotoData.Bitmap -> Frames.bitmapToJpeg(photo.bitmap)
                  is PhotoData.HEIC -> Frames.heicToJpeg(photo.data)
                }
          }
          .onFailure { error, _ -> log("Photo from the glasses: ${error.description}") }
    }
    return result
  }

  private fun instructions(hasImage: Boolean): String {
    val picture =
        if (hasImage) {
          "A frame from the glasses camera is attached to the question: it is what the user " +
              "sees right now. Use it when the question is about what is in front of them, and " +
              "do not describe it unasked. If what they ask about is not visible or not " +
              "legible in the frame, say so."
        } else {
          "There is no camera frame right now. If the question is about what is in front of " +
              "the user, say that you cannot see it."
        }
    return "You are a voice assistant in smart glasses. The user talks to you out loud and your " +
        "answer is read aloud. Answer in the language of the question, briefly and to the " +
        "point: one to three sentences unless asked for more. No lists, markup, emoji or links. " +
        picture
  }

  private fun cleanForSpeech(text: String): String =
      text.replace(Regex("[*#`_>|]"), "").replace(Regex("\\s+"), " ").trim()

  // ---- conversation: live voice ----

  private fun startLive() {
    scope.launch {
      val key = SecureStore.get(app, GEMINI_KEY)
      if (key == null) {
        fail("No Gemini API key")
        shutdown()
        return@launch
      }
      val wantGlasses = _state.value.glassesMic
      val onGlasses = AudioRouter.enableCall(app, wantGlasses)
      if (wantGlasses && !onGlasses) {
        log("Glasses audio unavailable over Bluetooth, using the phone")
      }
      if (!voiceActive) return@launch
      // As in the normal voice mode: you know it is on without looking at the phone. Said before
      // the microphone opens, so it does not hear itself.
      if (_state.value.clawMode) {
        withTimeoutOrNull(ACTIVE_PHRASE_MAX_MS) {
          prepareSpeech(_state.value, onGlasses)
          if (voiceActive) {
            tts?.speak(activePhrase())
            awaitSpeechEnd()
          }
        }
        if (!voiceActive) return@launch
      }
      if (useOfflineWake()) {
        liveWaking = true
        lastActivityAt = SystemClock.elapsedRealtime()
        watchIdle()
        log("Live voice opens with the wake phrase and closes after ${LIVE_SILENCE_MS / 1000} s of silence")
        liveWaitWake(key)
      } else {
        log("Live voice without the offline wake phrase: Gemini hears everything until you stop")
        connectLive(key)
      }
    }
  }

  /** Live voice: waits for the wake phrase on the phone, sending nothing to Gemini meanwhile. */
  private fun liveWaitWake(key: String) {
    if (!voiceActive || !liveWaking || wakeJob?.isActive == true) return
    if (pendingLiveNotes.isNotEmpty()) {
      openLive(key)
      return
    }
    releaseCamera()
    update { it.copy(phase = Phase.LISTENING, partial = "") }
    val listener = hotword ?: Hotword(app).also { hotword = it }
    val input = AudioRouter.inputDevice(app)
    log("Waiting for the wake phrase on the ${if (input != null) "glasses" else "phone"} microphone, nothing goes to Gemini")
    wakeJob =
        scope.launch {
          var heard = ""
          var tries = 0
          while (true) {
            try {
              heard = listener.await(input, { log("Wake model heard: $it") }, voiceCheck())
              break
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
              // Right after Gemini closes, its microphone may not be free yet.
              tries += 1
              if (tries < 3) {
                delay(700L * tries)
                continue
              }
              offlineWakeBroken = true
              liveWaking = false
              log("Offline wake phrase failed (${e.message}), Gemini Live stays open")
              wakeJob = null
              if (voiceActive) connectLive(key)
              return@launch
            }
          }
          wakeJob = null
          if (!voiceActive || !liveWaking || heard.isEmpty()) return@launch
          log("Wake phrase heard, opening Gemini Live")
          openLive(key)
          openCamera()
        }
  }

  /** Opens Gemini for one conversation; a silence closes it again. */
  private fun openLive(key: String) {
    wakeJob?.cancel()
    wakeJob = null
    markLive()
    liveAttempt = 0
    liveBeepOnReady = true
    connectLive(key)
    watchLiveSilence(key)
  }

  /** Something for Gemini to say while it waits for the wake phrase: it opens to say it. */
  private fun noteForClosedLive(note: String) {
    pendingLiveNotes += note
    val key = SecureStore.get(app, GEMINI_KEY) ?: return
    if (live == null) openLive(key)
  }

  private fun markLive() {
    val now = SystemClock.elapsedRealtime()
    liveLastActivity = now
    lastActivityAt = now
  }

  private fun watchLiveSilence(key: String) {
    liveSilenceJob?.cancel()
    liveSilenceJob =
        scope.launch {
          while (voiceActive && liveWaking && live != null) {
            delay(2000)
            val phase = _state.value.phase
            val busy = liveTools.isNotEmpty() || phase == Phase.SPEAKING || phase == Phase.CONNECTING ||
                pendingLiveNotes.isNotEmpty()
            if (busy) {
              markLive()
              continue
            }
            if (SystemClock.elapsedRealtime() - liveLastActivity >= LIVE_SILENCE_MS) {
              log("${LIVE_SILENCE_MS / 1000} s without talking: Gemini closed until the wake phrase")
              val session = live
              live = null
              session?.stop()
              liveTurnDone = true
              liveSilenceJob = null
              update { it.copy(phase = Phase.LISTENING, partial = "") }
              MediaWatch.beep(starting = false)
              // Let Gemini's microphone go before the wake listener takes it.
              delay(500)
              // Something else (a gesture, a message) may have opened it meanwhile.
              if (live == null) liveWaitWake(key)
              return@launch
            }
          }
        }
  }

  /** Gemini Live with the agent: what Gemini answers itself and what it passes on. */
  private fun clawLiveInstructions(): String =
      "You are Claw, the user's personal assistant, speaking through their smart glasses. " +
          "You hear the user. You do not see all the time: when the user asks about anything " +
          "they are looking at (what is this, read this, how does this look), call look first " +
          "and answer from the picture it gives you. Talk like a person, short and natural: one to three " +
          "sentences unless asked for more. Answer in the language the user speaks; Spanish " +
          "means Spain Spanish. " +
          "You are the voice. The one who knows the user's life is Claw on their own computer, " +
          "reached with the ask_claw tool. Call ask_claw for anything about the user's own life " +
          "or data (calendar, trips, flights, hotels, bookings, messages, email, notes, health, " +
          "money, home, work), for anything current or local (news, weather, opening hours, " +
          "bars, restaurants, reviews, directions, prices), and for anything to do (send a " +
          "message, book, remind, note down, look something up). Answer by yourself only small " +
          "talk, general knowledge that does not change, translations, maths and what you see " +
          "with look. When in doubt, call ask_claw. Never invent personal facts, " +
          "times, prices or bookings. You do not know where the user is, but Claw does: the " +
          "phone sends Claw the user's location with every question. So never say you cannot " +
          "access the location; for where the user is, what is near, how to get somewhere or " +
          "the weather here, call ask_claw. " +
          "Before calling ask_claw say only two or three words, like \"Lo miro\" or \"Un " +
          "momento\", then call it: a waiting tune plays while Claw works. It is not the user's: " +
          "never comment on it or try to name it. Write the question " +
          "complete and self-contained, because Claw does not hear this conversation: include " +
          "names, dates and what \"this\" or \"here\" refers to. Set look to true when Claw " +
          "needs to see what is in front of the user. " +
          "When the answer comes back, tell it in your own words, spoken: no lists, links, ids " +
          "or markdown, but keep names, numbers, times and prices exact. If Claw asks something " +
          "back, ask the user. Respond only to speech addressed to you."

  private fun clawLiveTools(): JSONArray {
    val params =
        JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put(
                        "question",
                        JSONObject()
                            .put("type", "STRING")
                            .put(
                                "description",
                                "The user's request, complete and self-contained, in the " +
                                    "user's language.",
                            ),
                    )
                    .put(
                        "look",
                        JSONObject()
                            .put("type", "BOOLEAN")
                            .put(
                                "description",
                                "True to attach the current picture from the glasses' camera.",
                            ),
                    ),
            )
            .put("required", JSONArray().put("question"))
    val ask =
        JSONObject()
            .put("name", "ask_claw")
            .put(
                "description",
                "Asks Claw, the user's own assistant on their computer. It knows their calendar, " +
                    "trips, bookings, messages, email, notes and health, searches the web, " +
                    "looks up places and reviews near the user, and does things for them. " +
                    "Returns Claw's answer as text.",
            )
            .put("parameters", params)
    val look =
        JSONObject()
            .put("name", "look")
            .put(
                "description",
                "Takes a picture with the camera of the user's glasses right now and returns " +
                    "it. Call it whenever the user asks about what they are " +
                    "looking at.",
            )
    return JSONArray()
        .put(JSONObject().put("functionDeclarations", JSONArray().put(ask).put(look)))
  }

  /**
   * One question from Gemini to the agent. A quick answer goes back as the tool result; a slow
   * one gets "still on it" after [LIVE_CLAW_WAIT_MS] and arrives later as a note, so the voice
   * never hangs on the agent.
   */
  private fun handleLiveTool(session: GeminiLive, id: String, name: String, args: JSONObject) {
    if (name == "look") {
      lookForLive(session, id, name)
      return
    }
    if (name != "ask_claw") {
      session.sendToolResponse(id, name, "Unknown tool")
      return
    }
    val question = args.optString("question").trim()
    if (question.isEmpty()) {
      session.sendToolResponse(id, name, "Empty question, ask the user again.")
      return
    }
    // A loop guard: Gemini asking again and again because an answer did not fit.
    if (liveAsksSinceUser >= LIVE_MAX_ASKS) {
      log("Not asking the agent again (already ${liveAsksSinceUser} times since you spoke)")
      session.sendToolResponse(
          id,
          name,
          "Claw was already asked about this. Do not ask again: tell the user what Claw said, " +
              "or that you could not find it.",
      )
      return
    }
    liveAsksSinceUser += 1
    val look = args.optBoolean("look", false)
    log("Asking the agent: $question" + if (look) " (with picture)" else "")
    update { it.copy(phase = Phase.THINKING, question = question) }
    val startedAt = SystemClock.elapsedRealtime()
    liveAsking[id] = session
    holdLiveMic()
    liveTools[id] =
        scope.launch {
          var handedOff = false
          val result = CompletableDeferred<Result<String>>()
          var askJob: Job? = null
          val chime =
              launch {
                delay(LIVE_CHIME_DELAY_MS)
                withTimeoutOrNull(5000) { _state.first { it.phase != Phase.SPEAKING } }
                AudioRouter.setThinking(true)
              }
          try {
            val settings = _state.value
            val token = SecureStore.get(app, CLAW_TOKEN)
            if (token == null) {
              session.sendToolResponse(id, name, "The bridge token is missing on the phone. Tell the user.")
              return@launch
            }
            val jpeg = if (look) withContext(Dispatchers.Default) { acquireFrame() } else null
            if (jpeg != null) {
              val preview = withContext(Dispatchers.Default) { Frames.preview(jpeg) }
              update { it.copy(frame = preview, frameInfo = Frames.info) }
            }
            askJob =
                scope.launch {
                  val where = if (settings.shareLocation) PhoneLocation.current(app) else null
                  log(
                      when {
                        where != null -> "Location sent to the agent (±${where.accuracyM.toInt()} m)"
                        !settings.shareLocation -> "Location not sent: sharing is off"
                        !PhoneLocation.granted(app) -> "Location not sent: no location permission"
                        else -> "Location not sent: no fix yet"
                      })
                  result.complete(
                      runCatching {
                        Claw.ask(settings.clawUrl, token, question, speechLanguage(), jpeg, where)
                      }
                  )
                }
            val quick = withTimeoutOrNull(LIVE_CLAW_WAIT_MS) { result.await() }
            chime.cancel()
            AudioRouter.setThinking(false)
            liveAsking.remove(id)
            holdLiveMic()
            if (quick != null) {
              liveTools.remove(id)
              deliverAnswer(session, id, name, question, quick, startedAt)
              return@launch
            }
            // Slow: let Gemini say so, keep the conversation free, and pass the answer on later.
            handedOff = true
            liveTools.remove(id)
            log("The agent is taking long, Gemini says it is on it")
            session.sendToolResponse(
                id,
                name,
                "Claw is still working on it. Tell the user in a few words that Claw is still " +
                    "on it and you will tell them as soon as it answers. Do not guess the answer.",
            )
            val late = result.await()
            deliverAnswer(null, id, name, question, late, startedAt)
          } finally {
            chime.cancel()
            if (!handedOff) askJob?.cancel()
            liveTools.remove(id)
            liveAsking.remove(id)
            holdLiveMic()
            if (liveTools.isEmpty()) AudioRouter.setThinking(false)
          }
        }
    // It may have finished before it was stored, e.g. without a token.
    if (liveTools[id]?.isCompleted == true) liveTools.remove(id)
  }

  /** While a question is waiting for its answer, Gemini hears nothing and only stop words count. */
  private fun holdLiveMic() {
    live?.held = liveAsking.isNotEmpty()
  }

  /** "Para" while the agent thinks: drops the question and tells Gemini not to insist. */
  private fun stopLiveAsk(why: String = "Stop word heard") {
    if (liveAsking.isEmpty()) return
    log("$why, question dropped")
    val dropped = liveAsking.toMap()
    liveAsking.clear()
    dropped.forEach { (id, session) ->
      liveTools.remove(id)?.cancel()
      if (session === live) {
        session.sendToolResponse(
            id,
            "ask_claw",
            "The user said stop and no longer wants this. Say only \"Vale\" and wait. Do not ask again.",
        )
      }
    }
    AudioRouter.setThinking(false)
    holdLiveMic()
    update { it.copy(phase = Phase.LISTENING) }
  }

  /** The agent's answer to Gemini: as the tool result, or as a note when the call is over. */
  private fun deliverAnswer(
      session: GeminiLive?,
      id: String,
      name: String,
      question: String,
      result: Result<String>,
      startedAt: Long,
  ) {
    val latency = SystemClock.elapsedRealtime() - startedAt
    val text =
        result.fold(
            onSuccess = { answer ->
              log("Agent answered in ${latency / 1000}s")
              update { it.copy(answer = answer, latencyMs = latency) }
              answer
            },
            onFailure = { e ->
              val unauthorized = e is ClawException && e.status == 401
              val why = if (unauthorized) "the bridge rejected the token" else "the bridge did not answer"
              fail(if (unauthorized) "Bridge rejected the token" else "Bridge request failed: ${e.message}")
              "Claw could not be reached: $why. Tell the user briefly."
            },
        )
    val current = live
    if (current == null || (_state.value.phase == Phase.CONNECTING && session == null)) {
      // Gemini closed after a silence (or is opening): the answer opens it to be told.
      if (liveWaking && voiceActive) noteForClosedLive("Claw's answer to '$question': $text. Tell the user now, briefly.")
      return
    }
    if (session != null && session === current) {
      current.sendToolResponse(id, name, text)
    } else {
      // The tool call is over (slow answer) or the connection was renewed meanwhile.
      current.sendNote("Claw's answer to \"$question\": $text\nTell the user now, briefly.")
    }
  }

  /** A picture for Gemini only when it needs one, instead of a stream of them. */
  private fun lookForLive(session: GeminiLive, id: String, name: String) {
    liveTools[id] =
        scope.launch {
          try {
            val jpeg = withContext(Dispatchers.Default) { acquireFrame() }
            if (live !== session) return@launch
            if (jpeg == null) {
              log("No picture from the glasses for Gemini")
              session.sendToolResponse(id, name, "The camera gave no picture. Tell the user briefly.")
              return@launch
            }
            val preview = withContext(Dispatchers.Default) { Frames.preview(jpeg) }
            update { it.copy(frame = preview, frameInfo = Frames.info) }
            log("Picture sent to Gemini")
            session.sendToolResponse(
                id,
                name,
                "Here is the picture from the glasses. Answer from what it shows.",
                jpeg,
            )
          } finally {
            liveTools.remove(id)
          }
        }
    if (liveTools[id]?.isCompleted == true) liveTools.remove(id)
  }

  private fun cancelLiveTools() {
    liveTools.values.forEach { it.cancel() }
    liveTools.clear()
    liveAsking.clear()
    AudioRouter.setThinking(false)
  }

  private fun connectLive(key: String) {
    live?.stop()
    val claw = _state.value.clawMode
    val events = LiveEvents()
    val session =
        GeminiLive(
            apiKey = key,
            instructions = if (claw) clawLiveInstructions() else liveInstructions(),
            resumeHandle = if (liveAttempt == 0) liveHandle else null,
            fullSetup = liveAttempt < 2,
            bargeIn = _state.value.bargeIn,
            inputDevice = AudioRouter.inputDevice(app),
            callAudio = AudioRouter.isRouted,
            frameSource = { Frames.latestJpeg(LIVE_JPEG_QUALITY) },
            events = events,
            tools = if (claw) clawLiveTools() else null,
            voice = if (claw) LIVE_CLAW_VOICE else null,
            continuousVideo = !claw,
            stopWords = { hotword?.stopWords() },
        )
    events.owner = session
    live = session
    holdLiveMic()
    update { it.copy(phase = Phase.CONNECTING, partial = "") }
    session.start()
  }

  /** Session callbacks come from background threads; each is replayed on the main thread. */
  private class LiveEvents : GeminiLive.Events {
    var owner: GeminiLive? = null

    /** Drops callbacks from a session that has since been replaced or stopped. */
    private fun onMain(block: () -> Unit) {
      scope.launch { if (live === owner && voiceActive) block() }
    }

    override fun onReady() = onMain {
      liveDrops = 0
      liveTurnDone = true
      log(if (liveAttempt < 2) "Gemini Live connected" else "Gemini Live connected, basic setup")
      update { it.copy(phase = Phase.LISTENING, error = null) }
      markLive()
      // Opened by the wake phrase: the pip says it is listening now.
      if (liveBeepOnReady) {
        liveBeepOnReady = false
        if (pendingLiveNotes.isEmpty()) beep()
      }
      if (pendingLiveNotes.isNotEmpty()) {
        val notes = pendingLiveNotes.toList()
        pendingLiveNotes.clear()
        notes.forEach { owner?.sendNote(it) }
      }
    }

    override fun onUserText(delta: String) = onMain {
      markLive()
      liveAsksSinceUser = 0
      if (liveTurnDone) {
        liveTurnDone = false
        update { it.copy(question = delta, answer = "") }
      } else {
        update { it.copy(question = it.question + delta) }
      }
    }

    override fun onModelText(delta: String) = onMain {
      markLive()
      if (liveTurnDone) {
        liveTurnDone = false
        update { it.copy(question = "", answer = delta) }
      } else {
        update { it.copy(answer = it.answer + delta) }
      }
    }

    override fun onModelSpeaking(speaking: Boolean) = onMain {
      markLive()
      val idle = if (liveTools.isEmpty()) Phase.LISTENING else Phase.THINKING
      update { it.copy(phase = if (speaking) Phase.SPEAKING else idle) }
    }

    override fun onToolCall(id: String, name: String, args: JSONObject) = onMain {
      markLive()
      owner?.let { handleLiveTool(it, id, name, args) }
    }

    override fun onToolCancelled(ids: List<String>) = onMain {
      // The user spoke over it. The agent may still be working; its answer is then dropped.
      ids.forEach { liveTools.remove(it)?.cancel() }
      if (liveTools.isEmpty()) AudioRouter.setThinking(false)
    }

    override fun onStopWord() = onMain { stopLiveAsk() }

    override fun onTurnComplete() = onMain { liveTurnDone = true }

    override fun onResumeHandle(handle: String) = onMain { liveHandle = handle }

    override fun onGoAway() = onMain {
      // The server ends every connection after about ten minutes and says so in advance.
      val key = SecureStore.get(app, GEMINI_KEY)
      if (key != null) {
        log("Gemini is moving the conversation to a new connection")
        liveAttempt = 0
        connectLive(key)
      }
    }

    override fun onFrameSent(jpeg: ByteArray) {
      val preview = Frames.preview(jpeg)
      onMain { update { it.copy(frame = preview, frameInfo = Frames.info) } }
    }

    override fun onClosed(reason: String, wasReady: Boolean) = onMain {
      val key = SecureStore.get(app, GEMINI_KEY)
      if (key == null) {
        shutdown()
        return@onMain
      }
      val badKey =
          reason.contains("API key", ignoreCase = true) ||
              reason.contains("HTTP 401") ||
              reason.contains("HTTP 403")
      val outOfQuota =
          reason.contains("quota", ignoreCase = true) ||
              reason.contains("RESOURCE_EXHAUSTED") ||
              reason.contains("HTTP 429")
      when {
        badKey -> {
          fail("Gemini rejected the API key: $reason")
          shutdown()
        }
        outOfQuota -> {
          fail("Gemini quota reached: $reason")
          shutdown()
        }
        // Refused before the session opened: retry with fewer options each time.
        !wasReady -> {
          liveAttempt += 1
          if (liveAttempt > 2) {
            fail("Gemini refused the connection: $reason")
            shutdown()
          } else {
            log("Gemini closed the connection ($reason), retrying with fewer options")
            connectLive(key)
          }
        }
        else -> {
          liveDrops += 1
          if (liveDrops > 5) {
            fail("The connection to Gemini keeps dropping: $reason")
            shutdown()
          } else {
            log("Connection to Gemini lost ($reason), reconnecting")
            liveAttempt = 0
            val dropped = owner
            scope.launch {
              delay(400L * liveDrops)
              if (voiceActive && live === dropped) connectLive(key)
            }
          }
        }
      }
    }

    override fun onLog(message: String) {
      log(message)
    }
  }

  private fun liveInstructions(): String =
      "You are a voice assistant in smart glasses. You hear the user and see video from the " +
          "camera of their glasses: it is what is in front of them right now. Talk naturally " +
          "and briefly, like a person in conversation: one to three sentences unless asked " +
          "for more. Always answer in the language the user speaks to you. Use the video when " +
          "asked about what is visible, and do not describe it unasked. If what they ask " +
          "about is not visible or not legible, say so. Respond only to speech addressed to you."

  // ---- plumbing ----

  private fun prefs(): SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  private fun update(block: (UiState) -> UiState) {
    _state.update(block)
  }

  private fun fail(message: String) {
    log(message)
    update { it.copy(error = message) }
  }

  /** Safe from any thread. The log is on screen because there is no other way to see inside. */
  fun log(message: String) {
    Log.i(TAG, message)
    val snapshot =
        synchronized(logLines) {
          logLines.addLast("${clock.format(Date())}  $message")
          while (logLines.size > MAX_LOG) logLines.removeFirst()
          logLines.toList()
        }
    update { it.copy(log = snapshot) }
  }
}
