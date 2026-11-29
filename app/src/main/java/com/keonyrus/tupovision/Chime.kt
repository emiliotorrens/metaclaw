package com.keonyrus.tupovision

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * The soft "still thinking" cue: two quiet bell-like notes, then a pause, looping while the agent
 * works. Generated here as 16-bit mono PCM so it can be fed through the same call-audio track that
 * keeps the route to the glasses open; a separate player could end up on another audio path.
 */
object Chime {
  const val RATE = 16000
  private const val PERIOD_MS = 1600
  private const val NOTE_MS = 260
  private const val SECOND_NOTE_AT_MS = 180
  // Quiet on purpose: it sits under your attention, not over it.
  private const val LEVEL = 0.10

  // E5 then A5, a rising fourth, like a gentle "hmm?".
  private val NOTES = listOf(0 to 659.25, SECOND_NOTE_AT_MS to 880.0)

  /** One loop of the cue as PCM 16-bit little-endian, [RATE] Hz, mono. */
  val period: ByteArray by lazy { render() }

  internal fun render(): ByteArray {
    val samples = RATE * PERIOD_MS / 1000
    val out = ByteArray(samples * 2)
    val noteSamples = RATE * NOTE_MS / 1000
    val attack = RATE * 8 / 1000
    for (i in 0 until samples) {
      var v = 0.0
      for ((startMs, freq) in NOTES) {
        val k = i - RATE * startMs / 1000
        if (k < 0 || k >= noteSamples) continue
        val t = k.toDouble() / RATE
        // Short fade-in avoids a click; exponential decay gives the bell shape.
        val env = (if (k < attack) k.toDouble() / attack else 1.0) * exp(-t * 14.0)
        // A touch of the octave makes it rounder than a bare sine.
        v += env * (sin(2 * PI * freq * t) + 0.25 * sin(4 * PI * freq * t))
      }
      val s = (v * LEVEL * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      out[2 * i] = (s and 0xff).toByte()
      out[2 * i + 1] = ((s shr 8) and 0xff).toByte()
    }
    return out
  }
}
