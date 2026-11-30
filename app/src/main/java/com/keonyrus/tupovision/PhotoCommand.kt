package com.keonyrus.tupovision

/**
 * "Oye Claw, haz una foto": a request to keep a photo, not a question for the agent. Plain
 * Kotlin so it runs in unit tests. Only short, whole commands count, so "haz una foto y dime
 * qué pone" still goes to the agent with the picture.
 */
object PhotoCommand {
  private val SPANISH =
      Regex(
          "^(por favor )?(haz|hazme|haga|saca|sácame|sacame|toma|tómame|tomame|echa|hacer|sacar)" +
              "( una| la)? (foto|fotito|fotografía|fotografia|captura)" +
              "( de esto| a esto| de eso| ahora| ya| aquí| aqui)?( por favor)?$",
      )
  private val ENGLISH =
      Regex("^(please )?(take|snap|grab) (a|the) (photo|picture|pic|shot)( of this| now)?( please)?$")
  private val ALONE = Regex("^(foto|photo|picture)$")

  fun matches(question: String): Boolean {
    val q =
        question
            .lowercase()
            .replace(Regex("[¡!¿?.,;:]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    return SPANISH.matches(q) || ENGLISH.matches(q) || ALONE.matches(q)
  }
}
