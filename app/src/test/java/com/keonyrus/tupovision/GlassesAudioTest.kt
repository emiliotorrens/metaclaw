package com.keonyrus.tupovision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesAudioTest {
  @Test
  fun recognisesGlassesNames() {
    assertTrue(GlassesAudio.looksLikeGlasses("Ray-Ban Meta 0A1B"))
    assertTrue(GlassesAudio.looksLikeGlasses("RB Meta 06XQ"))
    assertTrue(GlassesAudio.looksLikeGlasses("Rayban Wayfarer"))
    assertTrue(GlassesAudio.looksLikeGlasses("Oakley Meta HSTN"))
    assertFalse(GlassesAudio.looksLikeGlasses("Mercedes-Benz"))
    assertFalse(GlassesAudio.looksLikeGlasses("MY CAR"))
    assertFalse(GlassesAudio.looksLikeGlasses("Metallica Buds"))
  }

  @Test
  fun prefersTheGlassesOverTheCar() {
    assertEquals(1, GlassesAudio.pick(listOf("SEAT Media System", "Ray-Ban Meta 0A1B")))
    assertEquals(0, GlassesAudio.pick(listOf("RB Meta 06XQ", "Pixel Buds")))
  }

  @Test
  fun singleUnknownHeadsetStillWorks() {
    assertEquals(0, GlassesAudio.pick(listOf("My glasses")))
  }

  @Test
  fun severalUnknownHeadsetsAreLeftAlone() {
    assertEquals(-1, GlassesAudio.pick(listOf("SEAT Media System", "Pixel Buds")))
    assertEquals(-1, GlassesAudio.pick(emptyList()))
  }
}
