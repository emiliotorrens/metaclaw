package com.keonyrus.tupovision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRuleTest {
  private val filter =
      MessageRule.Filter(
          apps = MessageRule.DEFAULT_APPS,
          groups = false,
          muted = MessageRule.parseMuted("Banco, claw ; Ofertas"),
      )

  @Test
  fun readsOneToOneChatsOfChosenApps() {
    assertTrue(MessageRule.shouldRead("com.whatsapp", "Ana", null, filter))
    assertTrue(MessageRule.shouldRead("com.google.android.apps.messaging", "+34 600", null, filter))
  }

  @Test
  fun skipsOtherAppsGroupsAndMutedNames() {
    assertFalse(MessageRule.shouldRead("org.telegram.messenger", "Ana", null, filter))
    assertFalse(MessageRule.shouldRead("com.whatsapp", "Ana", "Familia", filter))
    assertFalse(MessageRule.shouldRead("com.whatsapp", "Mi Banco", null, filter))
    assertFalse(MessageRule.shouldRead("com.whatsapp", "Claw", null, filter))
    assertFalse(MessageRule.shouldRead("com.whatsapp", "OFERTAS ya", null, filter))
    val withGroups = filter.copy(groups = true)
    assertTrue(MessageRule.shouldRead("com.whatsapp", "Ana", "Familia", withGroups))
    assertFalse(MessageRule.shouldRead("com.whatsapp", "Ana", "Ofertas del barrio", withGroups))
  }

  @Test
  fun emptyMutedListMutesNobody() {
    assertTrue(MessageRule.parseMuted(" , ;").isEmpty())
  }

  @Test
  fun spokenText() {
    assertEquals("WhatsApp, Ana: Llego tarde", MessageRule.spoken("WhatsApp", "Ana", null, "Llego tarde", true))
    assertEquals("Mensaje de Ana en Familia por WhatsApp.", MessageRule.spoken("WhatsApp", "Ana", "Familia", null, true))
    val long = "a".repeat(400)
    assertTrue(MessageRule.spoken("SMS", "Ana", null, long, true).length < 330)
  }

  @Test
  fun replyCommands() {
    assertEquals("Llego en diez minutos", MessageRule.replyText("responde que llego en diez minutos"))
    assertEquals("Vale, nos vemos allí", MessageRule.replyText("Contéstale que vale, nos vemos allí."))
    assertEquals("Ahora te llamo", MessageRule.replyText("dile ahora te llamo"))
    assertEquals("Sí, perfecto", MessageRule.replyText("Oye Claw, respóndele: sí, perfecto"))
    assertEquals("On my way", MessageRule.replyText("reply on my way"))
    assertEquals("I'm late", MessageRule.replyText("tell her that I'm late"))
  }

  @Test
  fun otherSentencesAreNotReplies() {
    assertNull(MessageRule.replyText("qué tiempo hace mañana"))
    assertNull(MessageRule.replyText("responde"))
    assertNull(MessageRule.replyText("dime la hora"))
    assertNull(MessageRule.replyText("respuesta correcta"))
  }

  @Test
  fun yesAndNo() {
    listOf("sí", "Sí, mándalo", "vale", "envíalo", "yes", "dale").forEach {
      assertEquals(it, true, MessageRule.answer(it))
    }
    listOf("no", "No, déjalo", "cancela", "mejor no").forEach {
      assertEquals(it, false, MessageRule.answer(it))
    }
    assertNull(MessageRule.answer("qué hora es en Tokio ahora mismo"))
    assertNull(MessageRule.answer(""))
  }

  @Test
  fun workAppsAreListedButOffByDefault() {
    assertEquals("Slack", MessageRule.APPS["com.Slack"])
    assertEquals("Teams", MessageRule.APPS["com.microsoft.teams"])
    assertFalse("com.Slack" in MessageRule.DEFAULT_APPS)
    assertFalse("com.microsoft.teams" in MessageRule.DEFAULT_APPS)
  }
}
