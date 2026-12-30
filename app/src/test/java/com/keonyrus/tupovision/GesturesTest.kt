package com.keonyrus.tupovision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GesturesTest {
  private val later = 10_000L

  @Test
  fun actsWhileWaitingAndCutsWhileBusy() {
    assertEquals(Gestures.Move.ACT, Gestures.decide(Phase.LISTENING, false, later))
    assertEquals(Gestures.Move.CUT, Gestures.decide(Phase.LISTENING, true, later))
    assertEquals(Gestures.Move.CUT, Gestures.decide(Phase.SPEAKING, false, later))
    assertEquals(Gestures.Move.CUT, Gestures.decide(Phase.THINKING, true, later))
  }

  @Test
  fun ignoresRepeatsAndMomentsWithoutVoice() {
    assertEquals(Gestures.Move.IGNORE, Gestures.decide(Phase.LISTENING, false, 200))
    assertEquals(Gestures.Move.IGNORE, Gestures.decide(Phase.PAUSED, false, later))
    assertEquals(Gestures.Move.IGNORE, Gestures.decide(Phase.CONNECTING, false, later))
    assertEquals(Gestures.Move.IGNORE, Gestures.decide(Phase.IDLE, false, later))
  }

  @Test
  fun unknownActionFallsBackToSee() {
    assertEquals(GestureAction.SEE, GestureAction.of(null))
    assertEquals(GestureAction.SEE, GestureAction.of("nope"))
    GestureAction.entries.forEach { assertEquals(it, GestureAction.of(it.id)) }
  }

  @Test
  fun requestsFollowTheLanguage() {
    assertNull(Gestures.request(GestureAction.LISTEN, "", "es-ES"))
    assertTrue(Gestures.request(GestureAction.TRANSLATE, "", "es-ES")!!.contains("al español"))
    assertTrue(Gestures.request(GestureAction.TRANSLATE, "", "en-US")!!.contains("into English"))
  }

  @Test
  fun customUsesYourWordsOrSeeWhenEmpty() {
    assertEquals("dime el precio", Gestures.request(GestureAction.CUSTOM, " dime el precio ", "es-ES"))
    assertEquals(
        Gestures.request(GestureAction.SEE, "", "es-ES"),
        Gestures.request(GestureAction.CUSTOM, "  ", "es-ES"))
  }

  @Test
  fun liveNoteOnlyNamesLookWhenItExists() {
    assertTrue(Gestures.liveNote("x", true).contains("Call look now"))
    assertFalse(Gestures.liveNote("x", false).contains("look"))
  }
}
