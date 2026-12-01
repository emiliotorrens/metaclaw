package com.keonyrus.tupovision

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The soft "still thinking" cue, looping while the agent works. A short wandering melody on a
 * pentatonic scale, so it never sounds wrong and does not repeat every second: four little
 * phrases that go up, down and around before the loop starts again (about 8 s).
 * Generated here as 16-bit mono PCM so it can be fed through the same call-audio track that
 * keeps the route to the glasses open; a separate player could end up on another audio path.
 */
object Chime {
  const val RATE = 16000
  internal const val PERIOD_MS = 8000
  private const val NOTE_MS = 520
  // Quiet on purpose: it sits under your attention, not over it.
  private const val LEVEL = 0.10

  // C major pentatonic, from A4 up to E6.
  private const val A4 = 440.00
  private const val C5 = 523.25
  private const val D5 = 587.33
  private const val E5 = 659.25
  private const val G5 = 783.99
  private const val A5 = 880.00
  private const val C6 = 1046.50

  /** (start ms, frequency, loudness 0..1). Each phrase is followed by a breath of silence. */
  private val NOTES =
      listOf(
          // 1: rising, like a question
          Triple(0, E5, 1.0), Triple(200, G5, 0.9), Triple(400, A5, 0.8),
          // 2: falling back
          Triple(1700, C6, 0.7), Triple(1900, A5, 0.8), Triple(2100, E5, 0.9),
          // 3: around the middle
          Triple(3600, D5, 1.0), Triple(3800, E5, 0.85), Triple(4000, G5, 0.85), Triple(4250, E5, 0.75),
          // 4: settling low
          Triple(5700, A4, 0.9), Triple(5900, C5, 0.9), Triple(6150, D5, 0.7),
      )

  /** One loop of the cue as PCM 16-bit little-endian, [RATE] Hz, mono. */
  val period: ByteArray by lazy { render() }

  internal fun render(): ByteArray {
    val samples = RATE * PERIOD_MS / 1000
    val out = ByteArray(samples * 2)
    val noteSamples = RATE * NOTE_MS / 1000
    val attack = RATE * 8 / 1000
    for (i in 0 until samples) {
      var v = 0.0
      for ((startMs, freq, gain) in NOTES) {
        val k = i - RATE * startMs / 1000
        if (k < 0 || k >= noteSamples) continue
        val t = k.toDouble() / RATE
        // Short fade-in avoids a click; exponential decay gives a soft marimba-like shape.
        val env = (if (k < attack) k.toDouble() / attack else 1.0) * exp(-t * 9.0)
        // A touch of the octave and a fifth above makes it rounder than a bare sine.
        v += gain * env * (sin(2 * PI * freq * t) + 0.2 * sin(4 * PI * freq * t) + 0.05 * sin(6 * PI * freq * t))
      }
      val s = (v * LEVEL * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      out[2 * i] = (s and 0xff).toByte()
      out[2 * i + 1] = ((s shr 8) and 0xff).toByte()
    }
    return out
  }
}
