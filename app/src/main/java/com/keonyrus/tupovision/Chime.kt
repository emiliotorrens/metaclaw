package com.keonyrus.tupovision

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * The soft "still thinking" cue, looping while the agent works: a quiet, slightly irregular
 * tick-tock, like a clock while someone thinks, with a short two- or three-note motif on a
 * pentatonic scale popping up every few seconds, different each time. The loop is 24 s long and
 * drawn from a fixed seed, so it sounds the same every time (and the same as agentring's waiting
 * melody) without repeating every couple of seconds.
 * Generated here as 16-bit mono PCM so it can be fed through the same call-audio track that
 * keeps the route to the glasses open; a separate player could end up on another audio path.
 */
object Chime {
  const val RATE = 16000
  internal const val PERIOD_MS = 24_000
  // Quiet on purpose: it sits under your attention, not over it.
  private const val LEVEL = 0.10
  private const val SEED = 11L

  // A minor pentatonic over two octaves, A3..E6 (MIDI): nothing can sound wrong.
  private val SCALE = intArrayOf(57, 60, 62, 64, 67, 69, 72, 74, 76, 79, 81, 84, 86, 88)
  private const val TICK = 81
  private const val TOCK = 76

  internal data class Note(
      val start: Double,
      val midi: Int,
      val gain: Double,
      val length: Double,
      val decay: Double,
      val bright: Double,
  )

  /** Numerical Recipes LCG, the same one agentring uses, so both draw the same notes. */
  private class Lcg(seed: Long) {
    private var s = seed and 0xFFFFFFFFL

    private fun next(): Long {
      s = (1664525L * s + 1013904223L) and 0xFFFFFFFFL
      return s ushr 8
    }

    fun below(n: Int): Int = (next() % n).toInt()

    fun unit(): Double = next().toDouble() / (1 shl 24).toDouble()
  }

  private fun hz(midi: Int): Double = 440.0 * 2.0.pow((midi - 69) / 12.0)

  /** One loop: a soft tick-tock, never perfectly even, and a little idea every few seconds. */
  internal fun notes(): List<Note> {
    val seconds = PERIOD_MS / 1000.0
    val r = Lcg(SEED)
    val out = mutableListOf<Note>()
    var t = 0.0
    var n = 0
    while (t < seconds - 0.6) {
      out += Note(t, if (n % 2 == 0) TICK else TOCK, 0.22, 0.08, 60.0, 0.6)
      t += 0.42 + 0.06 * r.unit()
      n++
    }
    t = 1.0
    while (t < seconds - 2.0) {
      val base = 4 + r.below(5)
      val motif = listOf(base, base + 1 + r.below(2), base + 3 + r.below(2)).take(2 + r.below(2))
      motif.forEachIndexed { j, step -> out += Note(t + j * 0.16, SCALE[step], 0.7, 0.8, 5.0, 0.2) }
      t += 2.2 + 1.8 * r.unit()
    }
    return out
  }

  /** One loop of the cue as PCM 16-bit little-endian, [RATE] Hz, mono. */
  val period: ByteArray by lazy { render() }

  internal fun render(): ByteArray {
    val samples = RATE * PERIOD_MS / 1000
    val mix = DoubleArray(samples)
    val attack = RATE * 6 / 1000
    for (note in notes()) {
      val s = (note.start * RATE).toInt()
      val w = 2 * PI * hz(note.midi) / RATE
      val len = minOf((note.length * RATE).toInt(), samples - s)
      for (i in 0 until len) {
        val x = w * i
        val env = minOf(i.toDouble() / attack, 1.0) * exp(-i.toDouble() / RATE * note.decay)
        mix[s + i] += note.gain * env * (sin(x) + note.bright * sin(2 * x) + 0.04 * sin(3 * x))
      }
    }
    val out = ByteArray(samples * 2)
    for (i in 0 until samples) {
      val v = Math.round(mix[i] * LEVEL * Short.MAX_VALUE).toInt()
          .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
      out[2 * i] = (v and 0xff).toByte()
      out[2 * i + 1] = ((v shr 8) and 0xff).toByte()
    }
    return out
  }
}
