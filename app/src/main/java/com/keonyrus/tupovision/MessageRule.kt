package com.keonyrus.tupovision

import java.text.Normalizer

/**
 * Which incoming messages MetaClaw reads aloud in the glasses, and how it understands a spoken
 * reply. Plain Kotlin, no Android, so it runs in unit tests.
 *
 * Reading message notifications and replying through their own "Reply" action follows
 * NotificationWatcher.kt in Claude Glasses by martucc (MIT). The filters (apps, groups, muted
 * names), the spoken reply commands and the read-back with yes/no are MetaClaw's own.
 */
object MessageRule {
  /** Messaging apps that can be chosen, package to the name that is spoken. */
  val APPS: Map<String, String> =
      linkedMapOf(
          "com.whatsapp" to "WhatsApp",
          "com.whatsapp.w4b" to "WhatsApp Business",
          "com.google.android.apps.messaging" to "SMS",
          "org.telegram.messenger" to "Telegram",
          "org.thoughtcrime.securesms" to "Signal",
          "com.Slack" to "Slack",
          "com.microsoft.teams" to "Teams",
      )

  /** Out of the box: one-to-one WhatsApp and SMS. Telegram is off, it is where the agent writes. */
  val DEFAULT_APPS: Set<String> = setOf("com.whatsapp", "com.google.android.apps.messaging")

  /** Longest text read aloud; the rest stays on the phone. */
  const val MAX_SPOKEN = 300

  data class Filter(val apps: Set<String>, val groups: Boolean, val muted: List<String>)

  /** Comma-separated names from settings, folded for matching. */
  fun parseMuted(raw: String): List<String> =
      raw.split(',', ';', '\n').map { fold(it).replace(Regex(" +"), " ").trim() }.filter { it.isNotEmpty() }

  fun shouldRead(pkg: String, sender: String, group: String?, filter: Filter): Boolean {
    if (pkg !in filter.apps) return false
    if (group != null && !filter.groups) return false
    val who = fold(sender).replace(Regex(" +"), " ")
    val where = group?.let { fold(it).replace(Regex(" +"), " ") }
    return filter.muted.none { m -> who.contains(m) || (where != null && where.contains(m)) }
  }

  /** What is said in the glasses for one message. */
  fun spoken(app: String, sender: String, group: String?, text: String?, spanish: Boolean): String {
    val from =
        if (group == null) sender
        else if (spanish) "$sender en $group" else "$sender in $group"
    if (text == null) {
      return if (spanish) "Mensaje de $from por $app." else "Message from $from on $app."
    }
    val body = if (text.length > MAX_SPOKEN) text.take(MAX_SPOKEN).trimEnd() + "…" else text
    return "$app, $from: $body"
  }

  private val REPLY =
      Regex(
          "^\\s*(?:(?:hey|oye)\\s+)?(?:claw\\s+)?(?:responde(?:le)?|contesta(?:le)?|di(?:le|selo)|escribe(?:le)?|" +
              "mandale|enviale|reply|answer|tell (?:him|her|them))\\b[\\s,:]*(?:que\\s+|that\\s+)?(.+)$",
      )

  /**
   * The text to send when the user says "responde que llego en diez minutos", "dile que vale",
   * "reply on my way"... Null when the sentence is not a reply command.
   */
  fun replyText(utterance: String): String? {
    val original = utterance.trim().trimEnd('.', '!', ' ')
    val folded = fold(original)
    val m = REPLY.find(folded) ?: return null
    val start = m.groups[1]!!.range.first
    // Folding keeps every character, so the same position in the original keeps accents and case.
    val text = original.substring(start).trim().trimStart(',', ':', ' ')
    if (text.isEmpty()) return null
    return text.replaceFirstChar { it.uppercase() }
  }

  private val YES =
      setOf("si", "vale", "venga", "dale", "envialo", "mandalo", "envia", "manda", "ok", "okay",
          "claro", "correcto", "yes", "yeah", "yep", "send", "sure")
  private val NO =
      setOf("no", "cancela", "cancelar", "nada", "dejalo", "espera", "nope", "cancel", "stop")

  /** True for a clear yes, false for a clear no, null when it is neither. Only a yes sends. */
  fun answer(utterance: String): Boolean? {
    val words = fold(utterance).split(' ').filter { it.isNotEmpty() }
    val first = words.firstOrNull() ?: return null
    if (first in NO) return false
    if (first in YES) return true
    if (words.size <= 3 && words.any { it in NO }) return false
    if (words.size <= 3 && words.any { it in YES }) return true
    return null
  }

  /**
   * Lower case, no accents, punctuation as spaces. One character out for each one in, so a
   * position in the result is the same position in [s].
   */
  fun fold(s: String): String {
    val sb = StringBuilder(s.length)
    for (c in s) {
      val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull() ?: c
      sb.append(if (base.isLetterOrDigit()) base.lowercaseChar() else ' ')
    }
    return sb.toString()
  }
}
