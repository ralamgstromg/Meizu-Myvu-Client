package com.myvu.client.ai.pipeline

import com.myvu.client.ai.AiClient
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class SmallModelTaskPipelineTest {

    private class FakeSmallClient(
        private val failFirstMap: Boolean = false
    ) : AiClient {
        val calls = AtomicInteger(0)
        override fun isConfigured(): Boolean = true

        override fun ask(question: String): String {
            val n = calls.incrementAndGet()
            if (failFirstMap && n == 1) throw IOException("simulated timeout")
            return when {
                question.contains("DIARIZACIÓN") || question.contains("Hablante") ->
                    "Hablante 1: Revisemos el despliegue.\nHablante 2: Listo para mañana."
                question.contains("PUNTOS:") || question.contains("Fragmento") ->
                    "PUNTOS:\n- Despliegue programado para mañana.\nTAREAS:\n- Validar APK release | Ana | Mañana"
                question.contains("Unifica") || question.contains("Consolida") ->
                    "- Despliegue programado para mañana tras validar el APK release."
                question.contains("mindmap") || question.contains("Mapa") ->
                    "mindmap\n  root((Reunión))\n    Despliegue\n      Validar APK"
                question.contains("etiquetas") || question.contains("tags") ->
                    "despliegue,apk,reunión"
                else -> "Resumen breve."
            }
        }
    }

    @Test
    fun mapReduceAndFallbackSucceedForMultiChunkInput() {
        val failingPrimary = FakeSmallClient(failFirstMap = true)
        val healthyFallback = FakeSmallClient(failFirstMap = false)

        val pipeline = SmallModelTaskPipeline { _ -> listOf(failingPrimary, healthyFallback) }
        val longText = (1..20).joinToString("\n\n") { "Bloque $it: Acuerdo sobre el despliegue de Myvu Client y pruebas." }

        val stages = mutableListOf<String>()
        val result = pipeline.analyze(
            title = "Sync Semanal",
            text = longText,
            config = PipelineConfig(chunkChars = 250, overlapChars = 30, includeDiarization = true),
            onProgress = { stages.add(it) }
        )

        assertTrue(result.chunkCount >= 2)
        assertTrue(result.summaryMarkdown.contains("Despliegue"))
        assertTrue(result.mindmapMermaid.contains("mindmap"))
        assertTrue(stages.isNotEmpty())

        val tasks = JSONArray(result.actionItemsJson)
        assertEquals(1, tasks.length()) // deduplicated across chunks
        assertEquals("Validar APK release", tasks.getJSONObject(0).getString("task"))
    }
}
