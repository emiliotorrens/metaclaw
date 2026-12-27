package com.keonyrus.tupovision

/**
 * The words that stop Claw while it thinks: "para", "cancela", "déjalo"... Nothing else the user
 * says then reaches Gemini. "Para" is also Spanish for "for", so it only counts said alone (or
 * with the name, "oye", "ya"...), never inside a sentence. Plain Kotlin, so it runs in unit tests.
 *
 * Tuned with tools/stop_test.py on synthetic speech, with and without the thinking tune in the
 * microphone: 42/45 orders heard, 80/80 sentences ignored. Keep both in sync.
 */
object StopRule {
  val STOP = setOf("para", "cancela", "cancelar", "déjalo", "basta", "cállate")
  /** May go with a stop word without making it a sentence. */
  val FILLER = setOf("clo", "clau", "hey", "oye", "ey", "hay", "hoy", "ya", "vale", "no")
  private val DECOYS =
      listOf(
          "parar", "parada", "parece", "pared", "cara", "pero", "por", "una", "un", "mesa", "dos",
          "casa", "que", "la", "el", "lo", "de", "en", "y", "a", "es", "esto", "mañana", "canela",
          "deja", "pasta", "sí", "hola", "mira", "mí", "qué", "ti", "eso", "todo", "ir", "hacer",
          "coche", "sirve", "café", "comer",
      )
  const val MIN_CONFIDENCE = 0.6

  val GRAMMAR: String =
      (STOP.sorted() + FILLER.sorted() + DECOYS + "[unk]").joinToString(",", "[", "]") { "\"$it\"" }

  /** Only stop words and fillers, at least one stop word, and clear enough when settled. */
  fun stops(words: List<WakeRule.Heard>): Boolean =
      words.any { it.word in STOP } &&
          words.all { it.word in FILLER || it.word in STOP && (it.confidence ?: 1.0) >= MIN_CONFIDENCE }
}
