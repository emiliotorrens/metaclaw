package com.keonyrus.tupovision

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Speech recognition for one utterance at a time. All calls and callbacks are on the main thread,
 * which is what SpeechRecognizer requires.
 */
class Stt(private val context: Context, private val callbacks: Callbacks) {
  interface Callbacks {
    fun onSpeechStart()

    fun onPartial(text: String)

    fun onFinal(text: String)

    fun onError(code: Int)
  }

  private var recognizer: SpeechRecognizer? = null
  // False once the current utterance has been delivered or cancelled, so late callbacks are dropped.
  private var active = false

  fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

  fun start(languageTag: String) {
    val current =
        recognizer
            ?: SpeechRecognizer.createSpeechRecognizer(context).also {
              it.setRecognitionListener(listener)
              recognizer = it
            }
    val intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
          putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
          putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
          putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
          putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
          // A hint only; recognizers are free to ignore it.
          putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
    active = true
    current.startListening(intent)
  }

  fun cancel() {
    active = false
    recognizer?.cancel()
  }

  fun destroy() {
    active = false
    recognizer?.destroy()
    recognizer = null
  }

  private fun firstResult(bundle: Bundle?): String =
      bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

  private val listener =
      object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}

        override fun onBeginningOfSpeech() {
          if (active) callbacks.onSpeechStart()
        }

        override fun onRmsChanged(rmsdB: Float) {}

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
          if (!active) return
          active = false
          callbacks.onError(error)
        }

        override fun onResults(results: Bundle?) {
          if (!active) return
          active = false
          callbacks.onFinal(firstResult(results))
        }

        override fun onPartialResults(partialResults: Bundle?) {
          if (active) callbacks.onPartial(firstResult(partialResults))
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
      }
}

/** The phone's text-to-speech engine, fed sentence by sentence as the answer streams in. */
class Tts(context: Context, private val onReady: (Boolean) -> Unit) {
  @Volatile
  var ready = false
    private set

  private var counter = 0
  private val engine: TextToSpeech

  init {
    engine =
        TextToSpeech(context.applicationContext) { status ->
          ready = status == TextToSpeech.SUCCESS
          onReady(ready)
        }
  }

  /** Returns false when the engine has no voice for this language. */
  fun configure(languageTag: String, throughCallAudio: Boolean): Boolean {
    val usage =
        if (throughCallAudio) AudioAttributes.USAGE_VOICE_COMMUNICATION
        else AudioAttributes.USAGE_ASSISTANT
    engine.setAudioAttributes(
        AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
    )
    engine.setSpeechRate(1.1f)
    val result = engine.setLanguage(Locale.forLanguageTag(languageTag))
    return result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
  }

  /**
   * Picks a male voice for the current language when the engine has one, so the glasses sound like
   * the agentring phone line. Android has no gender field: Google's voices are known by name, and
   * other engines usually say "male" in it. Returns the voice in use, or null if none was chosen.
   */
  fun preferMaleVoice(languageTag: String): String? {
    val wanted = Locale.forLanguageTag(languageTag)
    val candidates =
        runCatching { engine.voices }.getOrNull().orEmpty().filter {
          it.locale.language == wanted.language &&
              (wanted.country.isEmpty() || it.locale.country == wanted.country)
        }
    fun male(name: String): Boolean {
      val n = name.lowercase()
      return MALE_GOOGLE.any { n.startsWith(it) } || (n.contains("male") && !n.contains("female"))
    }
    val pick =
        candidates.filter { male(it.name) }.sortedBy { it.isNetworkConnectionRequired }.firstOrNull()
            ?: return null
    engine.voice = pick
    return pick.name
  }

  /** Every voice name for the language, for the log. */
  fun voiceNames(languageTag: String): List<String> {
    val lang = Locale.forLanguageTag(languageTag).language
    return runCatching { engine.voices }.getOrNull().orEmpty()
        .filter { it.locale.language == lang }.map { it.name }.sorted()
  }

  private companion object {
    /** Google speech services' male voices (Spain, US Spanish, US/UK English). */
    val MALE_GOOGLE =
        listOf(
            "es-es-x-eed", "es-es-x-eef", "es-us-x-esd", "es-us-x-esf",
            "en-us-x-iol", "en-us-x-iom", "en-us-x-tpd", "en-gb-x-gbb", "en-gb-x-gbd", "en-gb-x-rjs",
        )
  }

  fun speak(text: String) {
    counter += 1
    engine.speak(text, TextToSpeech.QUEUE_ADD, null, "utterance-$counter")
  }

  val isSpeaking: Boolean
    get() = engine.isSpeaking

  fun stop() {
    engine.stop()
  }

  fun shutdown() {
    engine.stop()
    engine.shutdown()
  }
}

/**
 * Sends call-style audio to the glasses: their microphone only works over the Bluetooth hands-free
 * link, and while that link is up the answer plays through it too.
 */
object AudioRouter {
  private const val ROUTE_TIMEOUT_MS = 3000L
  private const val CHIME_TAIL_MS = 600L
  private const val KEEP_ALIVE_RATE = 16000
  private var routed = false
  private var previousMode = AudioManager.MODE_NORMAL
  // Identity of the running keep-alive loop; a loop stops when it is no longer the current one.
  @Volatile private var keepAliveToken: Any? = null

  private var onHeadset = false
  // The device the call audio went to, so a dropped link can be told apart from other devices.
  private var routedId = -1
  var routedName: String = ""
    private set
  // Headset names seen by the last enable(), for the log when none of them looks like the glasses.
  var lastCandidates: List<String> = emptyList()
    private set
  // While set, the call-audio track plays the thinking chime instead of silence.
  @Volatile private var thinking = false
  @Volatile private var chimePos = 0
  @Volatile private var chimeEndedAt = 0L

  /** True while the thinking cue is heard, plus a moment for what is still on its way by Bluetooth. */
  val chimeAudible: Boolean
    get() = thinking || SystemClock.elapsedRealtime() - chimeEndedAt < CHIME_TAIL_MS

  val isRouted: Boolean
    get() = routed

  /**
   * Starts or stops the soft looping "still thinking" cue. With call audio up it rides the
   * keep-alive track, so it reaches the glasses on the same path as the voice; otherwise a short
   * sonification track plays it on its own.
   */
  fun setThinking(on: Boolean) {
    if (on == thinking) return
    chimePos = 0
    if (!on) chimeEndedAt = SystemClock.elapsedRealtime()
    thinking = on
    if (on && keepAliveToken == null) startStandaloneChime()
  }

  /** The next chunk of the chime loop, or the given silence when it is off. */
  private fun nextChunk(silence: ByteArray): ByteArray {
    if (!thinking) return silence
    val loop = Chime.period
    val out = ByteArray(silence.size)
    var pos = chimePos
    for (i in out.indices step 2) {
      out[i] = loop[pos]
      out[i + 1] = loop[pos + 1]
      pos = (pos + 2) % loop.size
    }
    chimePos = pos
    return out
  }

  private fun startStandaloneChime() {
    val minSize =
        AudioTrack.getMinBufferSize(
            Chime.RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    if (minSize <= 0) return
    val track =
        runCatching {
              AudioTrack.Builder()
                  .setAudioAttributes(
                      AudioAttributes.Builder()
                          .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                          .build(),
                  )
                  .setAudioFormat(
                      AudioFormat.Builder()
                          .setSampleRate(Chime.RATE)
                          .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                          .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                          .build(),
                  )
                  .setBufferSizeInBytes(minSize * 2)
                  .setTransferMode(AudioTrack.MODE_STREAM)
                  .build()
            }
            .getOrNull() ?: return
    if (track.state != AudioTrack.STATE_INITIALIZED) {
      track.release()
      return
    }
    Thread(
            {
              val chunk = ByteArray(Chime.RATE / 50 * 2)
              try {
                track.play()
                // Hands over to the keep-alive track if call audio comes up meanwhile.
                while (thinking && keepAliveToken == null) {
                  if (track.write(nextChunk(chunk), 0, chunk.size) < 0) break
                }
              } catch (e: Exception) {
                // Nothing to recover: the cue is only a courtesy.
              } finally {
                runCatching { track.stop() }
                track.release()
              }
            },
            "thinking-chime",
        )
        .apply { isDaemon = true }
        .start()
  }

  /**
   * Call-style audio for a live two-way conversation. Uses the glasses when [preferHeadset] is set
   * and they are connected, otherwise the phone's own microphone and loudspeaker. Call mode is
   * what switches on Android's echo cancellation, so it is set in both cases. Returns true when
   * the glasses carry the audio.
   */
  suspend fun enableCall(context: Context, preferHeadset: Boolean): Boolean {
    if (preferHeadset && enable(context)) return true
    if (routed) disable(context)
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    previousMode = audio.mode
    routed = true
    runCatching {
      audio.mode = AudioManager.MODE_IN_COMMUNICATION
      // Without this, call mode plays through the quiet earpiece.
      audio.availableCommunicationDevices
          .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
          ?.let { audio.setCommunicationDevice(it) }
    }
    startKeepAlive()
    return false
  }

  /**
   * The glasses microphone as a recording device, or null when audio is on the phone. It is the
   * input of the same headset that has the call audio: with a car kit also connected, the first
   * Bluetooth microphone in the list may well be the car's.
   */
  fun inputDevice(context: Context): AudioDeviceInfo? {
    if (!onHeadset) return null
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    return runCatching {
          val inputs =
              audio.getDevices(AudioManager.GET_DEVICES_INPUTS).filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
              }
          inputs.firstOrNull { routedName.isNotEmpty() && it.productName?.toString() == routedName }
              ?: inputs.firstOrNull { GlassesAudio.looksLikeGlasses(it.productName?.toString().orEmpty()) }
              ?: inputs.singleOrNull()
        }
        .getOrNull()
  }

  /** Returns true when microphone and speaker are now on a Bluetooth headset. */
  suspend fun enable(context: Context): Boolean {
    if (routed) return true
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val headset = pickHeadset(audio) ?: return false
    previousMode = audio.mode
    routed = true
    val accepted =
        runCatching {
              audio.mode = AudioManager.MODE_IN_COMMUNICATION
              audio.setCommunicationDevice(headset)
            }
            .getOrDefault(false)
    startKeepAlive()
    val connected =
        accepted &&
            withTimeoutOrNull(ROUTE_TIMEOUT_MS) {
              while (!sameDevice(audio.communicationDevice, headset)) delay(100)
              true
            } == true
    if (!connected) disable(context)
    onHeadset = connected
    if (connected) {
      routedId = headset.id
      routedName = headset.productName?.toString().orEmpty()
    }
    return connected
  }

  private fun sameDevice(current: AudioDeviceInfo?, wanted: AudioDeviceInfo): Boolean =
      current != null &&
          (current.id == wanted.id ||
              (current.type == wanted.type && current.productName == wanted.productName))

  /** The glasses among the call-audio headsets, never a car kit or other earbuds by mistake. */
  private fun pickHeadset(audio: AudioManager): AudioDeviceInfo? {
    val headsets =
        runCatching {
              audio.availableCommunicationDevices.filter {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
              }
            }
            .getOrNull() ?: return null
    val names = headsets.map { it.productName?.toString().orEmpty() }
    lastCandidates = names
    val index = GlassesAudio.pick(names)
    return if (index >= 0) headsets[index] else null
  }

  /** True when the glasses can take call audio now. */
  fun glassesAvailable(context: Context): Boolean {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    return pickHeadset(audio) != null
  }

  /** True when call audio was on a device that has since gone (glasses off, out of range). */
  fun routeLost(context: Context): Boolean {
    if (!routed || routedId < 0) return false
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    return runCatching { audio.availableCommunicationDevices.none { it.id == routedId } }
        .getOrDefault(false)
  }

  fun disable(context: Context) {
    if (!routed) return
    keepAliveToken = null
    thinking = false
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    runCatching { audio.clearCommunicationDevice() }
    runCatching { audio.mode = previousMode }
    routed = false
    onHeadset = false
    routedId = -1
    routedName = ""
  }

  /**
   * Android drops an app's call-audio route a few seconds after the app stops playing or recording
   * call audio itself. Recognition and speech run in system services, not in this process, so a
   * silent call-audio track keeps the route to the glasses open between sentences.
   */
  private fun startKeepAlive() {
    if (keepAliveToken != null) return
    val minSize =
        AudioTrack.getMinBufferSize(
            KEEP_ALIVE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    if (minSize <= 0) return
    val track =
        try {
          AudioTrack.Builder()
              .setAudioAttributes(
                  AudioAttributes.Builder()
                      .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                      .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                      .build(),
              )
              .setAudioFormat(
                  AudioFormat.Builder()
                      .setSampleRate(KEEP_ALIVE_RATE)
                      .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                      .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                      .build(),
              )
              .setBufferSizeInBytes(minSize * 2)
              .setTransferMode(AudioTrack.MODE_STREAM)
              .build()
        } catch (e: Exception) {
          return
        }
    if (track.state != AudioTrack.STATE_INITIALIZED) {
      track.release()
      return
    }
    val token = Any()
    keepAliveToken = token
    Thread(
            {
              // 20 ms of silence per write; the blocking write paces the loop.
              val silence = ByteArray(KEEP_ALIVE_RATE / 50 * 2)
              try {
                track.play()
                while (keepAliveToken === token) {
                  if (track.write(nextChunk(silence), 0, silence.size) < 0) break
                }
              } catch (e: Exception) {
                // The track died with the route; the next enable() starts a new one.
              } finally {
                if (keepAliveToken === token) keepAliveToken = null
                runCatching { track.stop() }
                track.release()
              }
            },
            "call-audio-keepalive",
        )
        .apply { isDaemon = true }
        .start()
  }
}

/** Cuts a stream of text into sentences so speech can start before the answer is complete. */
class SentenceChunker {
  private val buffer = StringBuilder()

  fun push(delta: String): List<String> {
    buffer.append(delta)
    val sentences = ArrayList<String>()
    while (true) {
      val cut = boundary()
      if (cut < 0) break
      val sentence = buffer.substring(0, cut).trim()
      buffer.delete(0, cut)
      if (sentence.isNotEmpty()) sentences.add(sentence)
    }
    return sentences
  }

  fun flush(): String? {
    val rest = buffer.toString().trim()
    buffer.setLength(0)
    return rest.ifEmpty { null }
  }

  /** Index just past the first sentence end, or -1. "3.5" and very short fragments do not split. */
  private fun boundary(): Int {
    for (i in buffer.indices) {
      val ch = buffer[i]
      val end =
          ch == '\n' ||
              ((ch == '.' || ch == '!' || ch == '?' || ch == '…') &&
                  i + 1 < buffer.length &&
                  buffer[i + 1].isWhitespace())
      if (end && i + 1 >= MIN_SENTENCE) return i + 1
    }
    return -1
  }

  private companion object {
    const val MIN_SENTENCE = 12
  }
}
