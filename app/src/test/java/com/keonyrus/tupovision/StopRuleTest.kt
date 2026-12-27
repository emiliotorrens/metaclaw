package com.keonyrus.tupovision

import com.keonyrus.tupovision.WakeRule.Heard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopRuleTest {
  private fun stops(text: String) = StopRule.stops(WakeRule.fromPartial(text))

  @Test
  fun stopsOnTheWordAlone() {
    assertTrue(stops("para"))
    assertTrue(stops("para para"))
    assertTrue(stops("oye clau para"))
    assertTrue(stops("no déjalo"))
  }

  @Test
  fun ignoresItInsideASentence() {
    assertFalse(stops("una mesa para dos"))
    assertFalse(stops("para mí un café"))
    assertFalse(stops("para [unk]"))
  }

  @Test
  fun needsAStopWordHeardClearly() {
    assertFalse(stops(""))
    assertFalse(stops("oye clau"))
    assertFalse(StopRule.stops(listOf(Heard("para", 0.4))))
    assertTrue(StopRule.stops(listOf(Heard("para", 0.9))))
  }
}
