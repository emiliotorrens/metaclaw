package com.keonyrus.tupovision

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.IOException
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Only my voice": a voice print of the owner, made once from a short recording, and a check of
 * each wake phrase against it. Uses sherpa-onnx with the 3D-Speaker CAM++ model in
 * assets/voiceid.onnx (fetched by scripts/get-voiceid.sh). Everything runs on the phone; the
 * recording is not kept, only the print (192 numbers).
 */
class VoiceId(private val context: Context) {
  private var extractor: SpeakerEmbeddingExtractor? = null

  /** True when the APK has the speaker model and this phone its library (arm64 only). */
  fun available(): Boolean =
      "arm64-v8a" in Build.SUPPORTED_ABIS &&
          runCatching { context.assets.list("")?.contains(MODEL) == true }.getOrDefault(false)

  private fun extractor(): SpeakerEmbeddingExtractor =
      extractor
          ?: SpeakerEmbeddingExtractor(
                  context.assets,
                  SpeakerEmbeddingExtractorConfig(model = MODEL, numThreads = 2),
              )
              .also { extractor = it }

  /** The normalised print of a stretch of 16 kHz audio. */
  @Synchronized
  fun embed(pcm: ShortArray): FloatArray {
    val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
    val ex = extractor()
    val stream = ex.createStream()
    try {
      stream.acceptWaveform(samples, Hotword.RATE)
      stream.inputFinished()
      return normalise(ex.compute(stream))
    } finally {
      stream.release()
    }
  }

  /** How alike a clip is to the saved print, from -1 to 1. */
  fun score(pcm: ShortArray, print: FloatArray): Float {
    val e = embed(pcm)
    if (e.size != print.size) return 0f
    var dot = 0f
    for (i in e.indices) dot += e[i] * print[i]
    return dot
  }

  /** A print from a longer recording: pieces with speech in them, averaged. */
  fun enroll(pcm: ShortArray): Pair<FloatArray, Int> {
    val piece = (Hotword.RATE * 2.5).toInt()
    val prints = mutableListOf<FloatArray>()
    var start = 0
    while (start + piece <= pcm.size) {
      val chunk = pcm.copyOfRange(start, start + piece)
      if (rms(chunk) >= MIN_RMS) prints += embed(chunk)
      start += piece
    }
    if (prints.size < 2) throw IOException("too little voice, speak closer and keep talking")
    val sum = FloatArray(prints[0].size)
    for (p in prints) for (i in sum.indices) sum[i] += p[i]
    return normalise(sum) to prints.size
  }

  /** Records [seconds] of audio from [device] (the glasses, or the phone mic when null). */
  @SuppressLint("MissingPermission") // RECORD_AUDIO is granted before this is offered
  suspend fun record(device: AudioDeviceInfo?, seconds: Int): ShortArray =
      withContext(Dispatchers.IO) {
        val total = Hotword.RATE * seconds
        val minBuffer =
            AudioRecord.getMinBufferSize(
                Hotword.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record =
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                Hotword.RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, 8192),
            )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
          record.release()
          throw IOException("the microphone is busy or not allowed")
        }
        device?.let { record.preferredDevice = it }
        val out = ShortArray(total)
        try {
          record.startRecording()
          var got = 0
          while (got < total) {
            val n = record.read(out, got, minOf(2048, total - got))
            if (n < 0) throw IOException("the microphone stopped")
            got += n
          }
        } finally {
          runCatching { record.stop() }
          record.release()
        }
        out
      }

  companion object {
    const val MODEL = "voiceid.onnx"
    /** Same voice scores about 0.5 to 0.8 on a one-second clip; others stay under 0.4. */
    const val THRESHOLD = 0.40f
    private const val MIN_RMS = 500.0

    fun rms(pcm: ShortArray): Double {
      if (pcm.isEmpty()) return 0.0
      var sum = 0.0
      for (s in pcm) sum += s.toDouble() * s
      return sqrt(sum / pcm.size)
    }

    fun encode(print: FloatArray): String = print.joinToString(",")

    fun decode(text: String?): FloatArray? =
        text?.split(",")?.mapNotNull { it.toFloatOrNull() }?.toFloatArray()?.takeIf { it.isNotEmpty() }

    private fun normalise(v: FloatArray): FloatArray {
      var sum = 0f
      for (x in v) sum += x * x
      val n = sqrt(sum)
      return if (n > 0f) FloatArray(v.size) { v[it] / n } else v
    }
  }
}
