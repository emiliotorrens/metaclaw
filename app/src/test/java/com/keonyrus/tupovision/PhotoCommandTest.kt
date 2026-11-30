package com.keonyrus.tupovision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCommandTest {
  @Test
  fun photoCommands() {
    listOf(
            "haz una foto",
            "Haz una foto.",
            "hazme una foto",
            "saca una foto de esto",
            "toma una foto",
            "foto",
            "haz foto",
            "por favor haz una foto",
            "take a photo",
            "Take a picture.",
        )
        .forEach { assertTrue(it, PhotoCommand.matches(it)) }
  }

  @Test
  fun questionsAboutThePicture() {
    listOf(
            "haz una foto y dime qué pone",
            "qué ves en esta foto",
            "mira esto",
            "cuántas fotos hay en la pared",
            "take a photo and tell me what it is",
            "",
        )
        .forEach { assertFalse(it, PhotoCommand.matches(it)) }
  }
}
