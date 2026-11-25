package com.myvu.client.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationSessionTest {

    @Test
    fun translateAndPushSplitsLongInputIntoSequentialBatchesAndPushesHudFrames() {
        val prompts = mutableListOf<String>()
        val client = object : AiClient {
            override fun isConfigured(): Boolean = true
            override fun ask(question: String): String {
                prompts.add(question)
                val body = question.substringAfterLast(":\n")
                return "ES($body)"
            }
        }

        val session = TranslationSession(null)
        session.start("es")
        val frames = mutableListOf<String>()
        val result = session.translateAndPush(
            text = "First long sentence to translate properly. Second long sentence that exceeds one small batch. Third sentence closes the paragraph.",
            client = client,
            maxBatchChars = 80,
            onHudFrame = { frames.add(it) }
        )

        assertTrue("Debe dividir en múltiples lotes", prompts.size >= 2)
        assertTrue("El segundo lote debe incluir pista de continuidad", prompts[1].contains("Contexto previo"))
        assertTrue(result.contains("ES("))
        assertTrue(frames.isNotEmpty())
        assertEquals(1, frames.count { it.contains("First") })
    }
}
