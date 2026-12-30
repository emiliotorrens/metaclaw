package com.keonyrus.tupovision

import java.util.Locale

/** What a double tap on the temple does when nothing is going on. */
enum class GestureAction(val id: String, val label: String, val hint: String) {
  SEE("see", "What am I seeing?", "One or two sentences about what is in front of you. Mostly text: it reads it."),
  READ("read", "Read it to me", "Reads the text in front of you as it is, without summing it up."),
  TRANSLATE("translate", "Translate it", "Reads the text in front of you in your language."),
  LISTEN("listen", "Listen to me", "Same as saying the wake phrase."),
  CUSTOM("custom", "My own request", "Whatever you write below, with a picture.");

  companion object {
    fun of(id: String?): GestureAction = entries.firstOrNull { it.id == id } ?: SEE
  }
}

/** The double tap: what it means at each moment and the words each action turns into. */
object Gestures {
  enum class Move { ACT, CUT, IGNORE }

  /** One double tap can arrive twice. */
  const val REPEAT_MS = 700L

  /** [busy]: a question or a picture is under way even if the phase still says listening. */
  fun decide(phase: Phase, busy: Boolean, sinceLastMs: Long): Move =
      when {
        sinceLastMs < REPEAT_MS -> Move.IGNORE
        phase == Phase.SPEAKING || phase == Phase.THINKING -> Move.CUT
        phase == Phase.LISTENING -> if (busy) Move.CUT else Move.ACT
        else -> Move.IGNORE
      }

  /** The request as if the user had said it. Null for [GestureAction.LISTEN]. */
  fun request(action: GestureAction, custom: String, languageTag: String): String? {
    val spanish = languageTag.startsWith("es", ignoreCase = true)
    val language = languageName(languageTag)
    return when (action) {
      GestureAction.LISTEN -> null
      GestureAction.SEE ->
          if (spanish)
              "Mira la foto y dime qué tengo delante, en una o dos frases. Si es sobre todo " +
                  "texto, léemelo."
          else
              "Look at the picture and tell me what is in front of me, in one or two sentences, " +
                  "in $language. If it is mostly text, read it to me."
      GestureAction.READ ->
          if (spanish)
              "Lee en voz alta el texto que se ve en la foto, tal cual, sin resumir ni comentar. " +
                  "Si no hay texto o no se lee bien, dímelo."
          else
              "Read aloud the text in the picture exactly as written, without summing it up or " +
                  "commenting. If there is no text or it is not legible, say so in $language."
      GestureAction.TRANSLATE ->
          if (spanish)
              "Traduce al español el texto que se ve en la foto y dime solo la traducción. Si no " +
                  "hay texto o no se lee bien, dímelo."
          else
              "Translate the text in the picture into $language and tell me only the translation. " +
                  "If there is no text or it is not legible, say so."
      GestureAction.CUSTOM -> custom.trim().ifEmpty { request(GestureAction.SEE, "", languageTag) }
    }
  }

  /** The same request for Gemini Live. [hasLook]: it takes the picture itself with that tool. */
  fun liveNote(request: String, hasLook: Boolean): String {
    val picture =
        if (hasLook)
            "Call look now, before saying anything, and answer from that picture; skip look only " +
                "if the request clearly has nothing to do with what they see."
        else "Answer from the current video."
    return "The user double-tapped the glasses. It is a shortcut for this request, as if they had " +
        "just said it: \"$request\" $picture Do not mention the tap or the picture."
  }

  private fun languageName(tag: String): String =
      Locale.forLanguageTag(tag).getDisplayLanguage(Locale.ENGLISH).ifEmpty { "English" }
}
