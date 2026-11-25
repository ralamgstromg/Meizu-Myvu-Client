package com.myvu.client.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationMemoryTest {

    @Test
    fun emptyMemoryRendersNothing() {
        assertEquals("", ConversationMemory().render())
    }

    @Test
    fun keepsOrderAndRoles() {
        val m = ConversationMemory()
        m.addUser("¿Quién ganó?")
        m.addAssistant("Colombia.")
        val out = m.render()
        assertTrue(out.indexOf("Usuario: ¿Quién ganó?") < out.indexOf("Asistente: Colombia."))
    }

    @Test
    fun dropsOldestTurnsBeyondLimit() {
        val m = ConversationMemory(maxTurns = 2)
        m.addUser("uno"); m.addAssistant("dos"); m.addUser("tres")
        val out = m.render()
        assertFalse(out.contains("uno"))
        assertTrue(out.contains("dos") && out.contains("tres"))
    }

    @Test
    fun expiresAfterIdleTime() {
        var now = 0L
        val m = ConversationMemory(idleExpiryMs = 1000, clock = { now })
        m.addUser("hola")
        now = 5000
        assertEquals("", m.render())
    }

    @Test
    fun respectsCharBudgetKeepingNewest() {
        val m = ConversationMemory(maxChars = 40)
        m.addUser("a".repeat(30)); m.addAssistant("b".repeat(30))
        val out = m.render()
        assertTrue(out.contains("b".repeat(30)))
        assertFalse(out.contains("a".repeat(30)))
    }

    @Test
    fun personaFromUnknownIdIsDefault() {
        assertEquals(Persona.AURA, Persona.fromId("???"))
    }
}
