package com.keonyrus.tupovision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChimeTest {
  private fun samples(): ShortArray {
    val b = Chime.render()
    return ShortArray(b.size / 2) { i ->
      ((b[2 * i].toInt() and 0xff) or (b[2 * i + 1].toInt() shl 8)).toShort()
    }
  }

  @Test
  fun loopIsWholeSamplesAtTheCallRate() {
    val b = Chime.render()
    assertEquals(0, b.size % 2)
    assertEquals(Chime.RATE * Chime.PERIOD_MS / 1000, b.size / 2)
  }

  @Test
  fun staysQuiet() {
    val peak = samples().maxOf { kotlin.math.abs(it.toInt()) }
    assertTrue("peak $peak", peak in 1500..(Short.MAX_VALUE / 3))
  }

  @Test
  fun endsInSilenceSoTheLoopDoesNotClick() {
    val s = samples()
    val tail = s.takeLast(Chime.RATE / 2)
    assertTrue(tail.all { kotlin.math.abs(it.toInt()) < 50 })
    assertTrue(kotlin.math.abs(s[0].toInt()) < 50)
  }

  @Test
  fun motifsChangeSoItIsNotMonotonous() {
    val motifs = Chime.notes().filter { it.gain > 0.5 }.groupBy { Math.round(it.start) }
    assertTrue(motifs.size >= 6)
    assertTrue(motifs.values.map { m -> m.map { it.midi } }.toSet().size >= 4)
  }

  @Test
  fun sameNotesAsAgentring() {
    // First motifs drawn by agentring's chime.py with the same seed.
    val first = Chime.notes().filter { it.gain > 0.5 }.take(5).map { it.midi }
    assertEquals(listOf(69, 74, 72, 74, 72), first)
  }
}
