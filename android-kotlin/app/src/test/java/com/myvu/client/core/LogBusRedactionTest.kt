package com.myvu.client.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogBusRedactionTest {

    @Test
    fun redactsApiKeysAndBearerTokens() {
        val out = LogBus.redact("Authorization: Bearer abcdef1234567890XYZ y key=sk-ABCDEFGH12345678")
        assertFalse(out.contains("abcdef1234567890XYZ"))
        assertFalse(out.contains("ABCDEFGH12345678"))
    }

    @Test
    fun redactsEmails() {
        assertFalse(LogBus.redact("cuenta user.name@example.com ok").contains("user.name@example.com"))
    }

    @Test
    fun keepsPlainMessages() {
        assertTrue(LogBus.redact("Conectando a gafas (intento 2)") == "Conectando a gafas (intento 2)")
    }

    @Test
    fun historyIsConsistentUnderConcurrentWrites() {
        LogBus.clear()
        val writers = (1..4).map { n ->
            Thread { repeat(500) { LogBus.log("w$n-$it") } }
        }
        writers.forEach { it.start() }
        repeat(200) { LogBus.entries(); LogBus.history() }
        writers.forEach { it.join() }
        assertTrue(LogBus.entries().size <= 2000)
    }
}
