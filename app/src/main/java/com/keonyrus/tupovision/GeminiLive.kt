package com.keonyrus.tupovision

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * One connection to the Gemini Live API: microphone audio and camera frames go up, the model's
 * voice comes down, all over a single WebSocket. The model hears and speaks by itself, so there is
 * no separate speech recognition or synthesis and the user can interrupt it by talking.
 *
 * Wire format follows https://ai.google.dev/api/live. A connection lives for about ten minutes;
 * the owner reconnects with the resumption handle to keep the conversation.
 *
 * Callbacks arrive on background threads.
 */
class GeminiLive(
    private val apiKey: String,
    private val instructions: String,
    private val resumeHandle: String?,
    /** False sends only the fields every Live model accepts, as a fallback when setup is refused. */
    private val fullSetup: Boolean,
    /** When false the microphone is silenced while the model speaks, for setups with echo. */
    private val bargeIn: Boolean,
    private val inputDevice: AudioDeviceInfo?,
    private val callAudio: Boolean,
    private val frameSource: () -> ByteArray?,
    private val events: Events,
    /** Function declarations the model may call, sent as the setup's tools. */
    private val tools: JSONArray? = null,
    /** Prebuilt voice name, e.g. "Charon"; null keeps the model's default. */
    private val voice: String? = null,
    /** False: no video stream, only the pictures passed to [sendFrame]. */
    private val continuousVideo: Boolean = true,
    /** Listens for "para" and the like while [held]; called and closed on the microphone thread. */
    private val stopWords: (() -> Hotword.StopWords?)? = null,
) {
  interface Events {
    fun onReady()

    fun onUserText(delta: String)

    fun onModelText(delta: String)

    fun onModelSpeaking(speaking: Boolean)

    fun onTurnComplete()

    fun onResumeHandle(handle: String)

    fun onGoAway()

    fun onFrameSent(jpeg: ByteArray)

    fun onClosed(reason: String, wasReady: Boolean)

    fun onLog(message: String)

    /** The model calls a declared tool; answer with [sendToolResponse] and the same id. */
    fun onToolCall(id: String, name: String, args: JSONObject) {}

    /** The model dropped tool calls it no longer waits for, usually because the user spoke. */
    fun onToolCancelled(ids: List<String>) {}

    /** The user said a stop word while the microphone was [held]. */
    fun onStopWord() {}
  }

  companion object {
    const val MODEL = "gemini-3.8-live"
    private const val URL =
        "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val MIC_RATE = 16000
    private const val VOICE_RATE = 24000
    // 40 ms of 16-bit mono audio per message.
    private const val MIC_CHUNK_BYTES = MIC_RATE / 25 * 2
    // The API takes at most one video frame per second.
    private const val FRAME_INTERVAL_MS = 1000L
    private const val PREVIEW_EVERY = 5

    private val client: OkHttpClient by lazy {
      OkHttpClient.Builder()
          .connectTimeout(15, TimeUnit.SECONDS)
          .readTimeout(0, TimeUnit.MILLISECONDS)
          .build()
    }
  }

  @Volatile private var socket: WebSocket? = null
  @Volatile private var ready = false
  @Volatile private var stopped = false
  @Volatile private var closedReported = false

  /** While the agent thinks: Gemini hears silence and only the stop words count. */
  @Volatile var held = false

  private val voiceQueue = LinkedBlockingQueue<ByteArray>()
  @Volatile private var track: AudioTrack? = null
  @Volatile private var speaking = false
  // Bumped on every interruption so the player drops the chunk it is in the middle of.
  @Volatile private var playbackEpoch = 0
  // Whether the model is still sending the current answer, and whether the rest of it is unwanted.
  @Volatile private var answering = false
  @Volatile private var discarding = false

  private val threads = CopyOnWriteArrayList<Thread>()

  fun start() {
    val request = Request.Builder().url(URL).header("x-goog-api-key", apiKey).build()
    socket = client.newWebSocket(request, listener)
    threads += thread("gemini-mic") { micLoop() }
    threads += thread("gemini-voice") { voiceLoop() }
    if (continuousVideo) threads += thread("gemini-video") { videoLoop() }
  }

  /** Safe to call from any thread, more than once. No [Events.onClosed] follows a stop. */
  fun stop() {
    if (stopped) return
    stopped = true
    closedReported = true
    ready = false
    runCatching { socket?.close(1000, "bye") }
    voiceQueue.clear()
    runCatching { track?.pause() }
    threads.forEach { it.interrupt() }
  }

  private fun thread(name: String, body: () -> Unit): Thread =
      Thread(
              {
                try {
                  body()
                } catch (e: InterruptedException) {
                  // stop() was called
                } catch (e: Exception) {
                  events.onLog("$name: ${e.javaClass.simpleName}: ${e.message}")
                }
              },
              name,
          )
          .apply {
            isDaemon = true
            start()
          }

  // ---- socket ----

  private val listener =
      object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          webSocket.send(setupMessage())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
          handle(text)
        }

        // The server sends its JSON in binary frames.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
          handle(bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
          webSocket.close(1000, null)
          reportClosed("code $code" + if (reason.isNotEmpty()) ": $reason" else "")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
          reportClosed("code $code" + if (reason.isNotEmpty()) ": $reason" else "")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
          val http = response?.let { "HTTP ${it.code} " }.orEmpty()
          reportClosed(http + (t.message ?: t.javaClass.simpleName))
        }
      }

  private fun reportClosed(reason: String) {
    if (closedReported) return
    closedReported = true
    val wasReady = ready
    ready = false
    stopped = true
    voiceQueue.clear()
    threads.forEach { it.interrupt() }
    events.onClosed(reason, wasReady)
  }

  private fun setupMessage(): String {
    val setup =
        JSONObject()
            .put("model", "models/$MODEL")
            .put(
                "generationConfig",
                JSONObject().put("responseModalities", JSONArray().put("AUDIO")),
            )
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instructions))),
            )
    if (tools != null) setup.put("tools", tools)
    if (fullSetup && voice != null) {
      setup.getJSONObject("generationConfig").put(
          "speechConfig",
          JSONObject().put(
              "voiceConfig",
              JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voice)),
          ),
      )
    }
    if (fullSetup) {
      setup
          .put("inputAudioTranscription", JSONObject())
          .put("outputAudioTranscription", JSONObject())
          // Without compression a session with video ends after two minutes.
          .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
          .put(
              "sessionResumption",
              if (resumeHandle != null) JSONObject().put("handle", resumeHandle) else JSONObject(),
          )
    }
    return JSONObject().put("setup", setup).toString()
  }

  private fun handle(text: String) {
    val message = runCatching { JSONObject(text) }.getOrNull() ?: return
    if (message.has("setupComplete")) {
      ready = true
      events.onReady()
      return
    }
    val content = message.optJSONObject("serverContent")
    if (content != null) {
      if (content.optBoolean("interrupted")) {
        answering = false
        discarding = false
        interruptPlayback()
      }
      val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
      if (parts != null) {
        answering = true
        for (i in 0 until parts.length()) {
          val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data")
          if (!data.isNullOrEmpty() && !discarding) voiceQueue.offer(Base64.decode(data, Base64.DEFAULT))
        }
      }
      val heard = content.optJSONObject("inputTranscription")?.optString("text")
      if (!heard.isNullOrEmpty()) events.onUserText(heard)
      val said = content.optJSONObject("outputTranscription")?.optString("text")
      if (!said.isNullOrEmpty()) events.onModelText(said)
      if (content.optBoolean("generationComplete") || content.optBoolean("turnComplete")) {
        answering = false
        discarding = false
      }
      if (content.optBoolean("turnComplete")) events.onTurnComplete()
    }
    val resumption = message.optJSONObject("sessionResumptionUpdate")
    if (resumption != null) {
      val handle = resumption.optString("newHandle")
      if (resumption.optBoolean("resumable") && handle.isNotEmpty()) events.onResumeHandle(handle)
    }
    if (message.has("goAway")) events.onGoAway()
    val calls = message.optJSONObject("toolCall")?.optJSONArray("functionCalls")
    if (calls != null) {
      for (i in 0 until calls.length()) {
        val call = calls.optJSONObject(i) ?: continue
        events.onToolCall(
            call.optString("id"),
            call.optString("name"),
            call.optJSONObject("args") ?: JSONObject(),
        )
      }
    }
    val cancelled = message.optJSONObject("toolCallCancellation")?.optJSONArray("ids")
    if (cancelled != null) {
      events.onToolCancelled((0 until cancelled.length()).map { cancelled.optString(it) })
    }
  }

  /**
   * The result of a tool call, for the model to put into words. A picture goes inside the same
   * response: sent apart as a video frame, the model answered without having seen it.
   */
  fun sendToolResponse(id: String, name: String, result: String, jpeg: ByteArray? = null) {
    val response =
        JSONObject()
            .put("id", id)
            .put("name", name)
            .put("response", JSONObject().put("result", result))
    if (jpeg != null) {
      val image =
          JSONObject()
              .put("mimeType", "image/jpeg")
              .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
      response.put("parts", JSONArray().put(JSONObject().put("inlineData", image)))
    }
    val message =
        JSONObject().put(
            "toolResponse",
            JSONObject().put("functionResponses", JSONArray().put(response)),
        )
    socket?.send(message.toString())
  }

  /** A text turn from the app, e.g. a late answer or a message to read out; the model replies. */
  fun sendNote(text: String) {
    val turn =
        JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", text)))
    val message =
        JSONObject().put(
            "clientContent",
            JSONObject().put("turns", JSONArray().put(turn)).put("turnComplete", true),
        )
    socket?.send(message.toString())
  }

  // ---- microphone up ----

  @SuppressLint("MissingPermission")
  private fun micLoop() {
    val minSize =
        AudioRecord.getMinBufferSize(
            MIC_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    if (minSize <= 0) {
      events.onLog("The microphone does not support 16 kHz")
      return
    }
    // The call-audio source is the one Android runs echo cancellation on, which is what lets the
    // model keep listening while it talks.
    val record =
        AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MIC_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minSize, MIC_CHUNK_BYTES * 4),
        )
    if (record.state != AudioRecord.STATE_INITIALIZED) {
      record.release()
      events.onLog("Could not open the microphone")
      return
    }
    var echoCanceler: AcousticEchoCanceler? = null
    var noiseSuppressor: NoiseSuppressor? = null
    var stopListener: Hotword.StopWords? = null
    var wasHeld = false
    try {
      if (inputDevice != null) record.setPreferredDevice(inputDevice)
      if (AcousticEchoCanceler.isAvailable()) {
        echoCanceler =
            AcousticEchoCanceler.create(record.audioSessionId)?.also { it.setEnabled(true) }
      }
      if (NoiseSuppressor.isAvailable()) {
        noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.also { it.setEnabled(true) }
      }
      record.startRecording()
      val routedTo = record.routedDevice?.productName ?: "unknown"
      events.onLog("Microphone: $routedTo")

      val chunk = ByteArray(MIC_CHUNK_BYTES)
      val silence = ByteArray(MIC_CHUNK_BYTES)
      val head = "{\"realtimeInput\":{\"audio\":{\"mimeType\":\"audio/pcm;rate=$MIC_RATE\",\"data\":\""
      while (!stopped) {
        val read = record.read(chunk, 0, chunk.size)
        if (read < 0) break
        if (read == 0 || !ready) continue
        // The thinking cue leaks into the microphone and Gemini takes it for a song it is being
        // asked about, so it hears silence while the cue plays.
        val holding = held
        if (holding) {
          if (!wasHeld) {
            if (stopListener == null) {
              stopListener =
                  runCatching { stopWords?.invoke() }
                      .onFailure { events.onLog("Stop words unavailable: ${it.message}") }
                      .getOrNull()
            }
            stopListener?.reset()
          }
          if (stopListener?.hears(chunk, read) == true) {
            held = false
            events.onStopWord()
          }
        }
        wasHeld = holding
        val muted = holding || (!bargeIn && speaking) || AudioRouter.chimeAudible
        val payload = Base64.encodeToString(if (muted) silence else chunk, 0, read, Base64.NO_WRAP)
        socket?.send("$head$payload\"}}}")
      }
    } finally {
      runCatching { record.stop() }
      runCatching { echoCanceler?.release() }
      runCatching { noiseSuppressor?.release() }
      record.release()
      runCatching { stopListener?.close() }
    }
  }

  // ---- model voice down ----

  private fun voiceLoop() {
    val minSize =
        AudioTrack.getMinBufferSize(
            VOICE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
    if (minSize <= 0) {
      events.onLog("The speaker does not support 24 kHz")
      return
    }
    val usage =
        if (callAudio) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT
    val player =
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(VOICE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            // About 200 ms: small enough that an interruption cuts the voice off quickly.
            .setBufferSizeInBytes(maxOf(minSize, VOICE_RATE * 2 / 5))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    if (player.state != AudioTrack.STATE_INITIALIZED) {
      player.release()
      events.onLog("Could not open the speaker")
      return
    }
    track = player
    try {
      player.play()
      while (!stopped) {
        val chunk = voiceQueue.poll(250, TimeUnit.MILLISECONDS)
        if (chunk == null) {
          if (speaking) {
            speaking = false
            events.onModelSpeaking(false)
          }
          continue
        }
        if (!speaking) {
          speaking = true
          events.onModelSpeaking(true)
        }
        val epoch = playbackEpoch
        var offset = 0
        while (offset < chunk.size && !stopped && epoch == playbackEpoch) {
          val written = player.write(chunk, offset, chunk.size - offset)
          if (written <= 0) break
          offset += written
        }
      }
    } finally {
      track = null
      runCatching { player.stop() }
      player.release()
    }
  }

  /**
   * Silences the model from the app, e.g. on a gesture. [restOfAnswer] also drops what is still
   * to come of this answer; false when a reply to a tool call follows and must be heard.
   */
  fun cutVoice(restOfAnswer: Boolean) {
    if (restOfAnswer && answering) discarding = true
    interruptPlayback()
  }

  /** The user started talking over the model: drop everything not yet played. */
  private fun interruptPlayback() {
    playbackEpoch += 1
    voiceQueue.clear()
    val player = track ?: return
    runCatching {
      player.pause()
      player.flush()
      player.play()
    }
  }

  // ---- camera up ----

  /** One picture into the model's video input, e.g. right before answering a tool call. */
  fun sendFrame(jpeg: ByteArray) {
    val data = Base64.encodeToString(jpeg, Base64.NO_WRAP)
    socket?.send("{\"realtimeInput\":{\"video\":{\"mimeType\":\"image/jpeg\",\"data\":\"" + data + "\"}}}")
  }

  private fun videoLoop() {
    val head = "{\"realtimeInput\":{\"video\":{\"mimeType\":\"image/jpeg\",\"data\":\""
    var lastFrame = -1L
    var sent = 0
    var misses = 0
    while (!stopped) {
      Thread.sleep(FRAME_INTERVAL_MS)
      if (!ready) continue
      // Nothing new from the glasses, nothing to send.
      val current = Frames.count
      if (current == lastFrame) {
        misses += 1
        if (misses == 8 && sent == 0) events.onLog("No video from the glasses yet, the model cannot see")
        continue
      }
      val jpeg = frameSource()
      if (jpeg == null) {
        misses += 1
        if (misses == 5 && sent == 0) {
          events.onLog("Frames arrive in a layout the app cannot read (${Frames.info}), the model cannot see")
        }
        continue
      }
      lastFrame = current
      socket?.send(head + Base64.encodeToString(jpeg, Base64.NO_WRAP) + "\"}}}")
      if (sent % PREVIEW_EVERY == 0) events.onFrameSent(jpeg)
      sent += 1
    }
  }
}
