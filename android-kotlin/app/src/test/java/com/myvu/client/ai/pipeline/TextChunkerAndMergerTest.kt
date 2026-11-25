package com.myvu.client.ai.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunkerAndMergerTest {

    @Test
    fun chunkTextRespectsMaxSizeAndOverlap() {
        val paragraphs = (1..12).joinToString("\n\n") { i ->
            "Párrafo $i con suficiente contenido para simular una transcripción larga de reunión número $i."
        }
        val chunks = TextChunker.chunkText(paragraphs, maxChunkChars = 240, overlapChars = 40)
        assertTrue("Debe dividir en múltiples fragmentos", chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("Cada fragmento debe caber en max + overlap (${chunk.length})", chunk.length <= 290)
        }
    }

    @Test
    fun splitSentencesProducesZeroOverlapBatches() {
        val text = "Primera oración corta. Segunda oración de prueba aquí! Tercera pregunta importante? Cuarta oración final."
        val batches = TextChunker.splitSentences(text, maxChunkChars = 80)
        assertTrue(batches.size >= 2)
        val joined = batches.joinToString(" ").replace("\n", " ").replace(Regex("\\s+"), " ").trim()
        assertEquals(text, joined)
    }

    @Test
    fun transcriptMergerDeduplicatesBoundaryOverlap() {
        val merged = TranscriptMerger.merge(
            listOf(
                "Hola equipo revisamos el presupuesto del tercer trimestre ahora",
                "presupuesto del tercer trimestre ahora pasamos a ingeniería"
            )
        )
        assertEquals("Hola equipo revisamos el presupuesto del tercer trimestre ahora pasamos a ingeniería", merged)
    }

    @Test
    fun transcriptMergerHandlesAccentsAndSingleOverlapSafely() {
        val merged = TranscriptMerger.merge(
            listOf(
                "Primera parte terminada en reunión",
                "reunion y seguimos con arquitectura"
            )
        )
        assertEquals("Primera parte terminada en reunión y seguimos con arquitectura", merged)
    }
}
