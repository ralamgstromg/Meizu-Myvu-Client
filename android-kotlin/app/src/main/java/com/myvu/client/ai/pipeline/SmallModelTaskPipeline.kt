package com.myvu.client.ai.pipeline

import com.myvu.client.ai.AiClient
import com.myvu.client.ai.ChatMessage
import com.myvu.client.core.LogBus
import com.myvu.client.core.MarkdownUtils
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

data class ActionItem(
    val task: String,
    val owner: String = "",
    val deadline: String = "",
    val completed: Boolean = false
)

data class DiarizedTurn(
    val speaker: String,
    val text: String,
    val startMs: Int = 0
)

data class MicroTaskResult(
    val summaryMarkdown: String,
    val actionItemsJson: String,
    val mindmapMermaid: String,
    val tagsCsv: String,
    val diarizedJson: String = "",
    val chunkCount: Int = 1
)

data class PipelineConfig(
    val chunkChars: Int = 1800,
    val overlapChars: Int = 120,
    val reduceBatchSize: Int = 4,
    val includeDiarization: Boolean = false,
    val includeTags: Boolean = true,
    val timeoutMs: Int = 90_000,
    val languageHint: String = "español"
)

/**
 * Executes heavy AI analysis (meetings, notes, reminders, long documents) as a sequence of
 * small, focused micro-tasks (Map -> Tree-Reduce -> Unify) tailored for small/local LLMs.
 *
 * Eliminates middle-text truncation and 5-in-1 giant JSON prompts that frequently fail on
 * compact models.
 */
class SmallModelTaskPipeline(
    private val clientsForPrompt: (systemPrompt: String) -> List<AiClient>
) {

    fun analyze(
        title: String,
        text: String,
        imagesBase64: List<Pair<String, String>> = emptyList(),
        config: PipelineConfig = PipelineConfig(),
        onProgress: (String) -> Unit = {}
    ): MicroTaskResult {
        val cleanTitle = title.ifBlank { "Nota" }

        // Micro-task 0: Visual context extraction (only if images are attached)
        val visualContext = if (imagesBase64.isNotEmpty()) {
            onProgress("📷 Extrayendo información de ${imagesBase64.size} imagen(es)...")
            extractVisualFacts(imagesBase64, config)
        } else {
            ""
        }

        val combinedText = buildString {
            append(text.trim())
            if (visualContext.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append("=== INFORMACIÓN EXTRAÍDA DE IMÁGENES ===\n")
                append(visualContext)
            }
        }.trim()

        if (combinedText.isBlank()) {
            return MicroTaskResult(
                summaryMarkdown = "*Sin contenido para analizar.*",
                actionItemsJson = "[]",
                mindmapMermaid = deterministicMindmap(cleanTitle, emptyList()),
                tagsCsv = ""
            )
        }

        val chunks = TextChunker.chunkText(
            combinedText,
            maxChunkChars = config.chunkChars,
            overlapChars = config.overlapChars
        ).ifEmpty { listOf(combinedText) }

        // Micro-task 1 (optional): Chunked diarization for meetings/recordings
        val diarizedTurns = mutableListOf<DiarizedTurn>()
        if (config.includeDiarization) {
            chunks.forEachIndexed { index, chunk ->
                onProgress(
                    if (chunks.size == 1) "🗣️ Identificando hablantes..."
                    else "🗣️ Diarizando parte ${index + 1}/${chunks.size}..."
                )
                diarizedTurns.addAll(diarizeChunk(chunk, config))
            }
        }

        // Micro-task 2 (Map): Extract key points & action items per chunk
        val chunkSummaries = mutableListOf<String>()
        val extractedTasks = mutableListOf<ActionItem>()

        chunks.forEachIndexed { index, chunk ->
            onProgress(
                if (chunks.size == 1) "🧩 Analizando puntos clave y tareas..."
                else "🧩 Analizando fragmento ${index + 1}/${chunks.size}..."
            )
            val mapped = mapChunk(chunk, index + 1, chunks.size, config)
            if (mapped.keyPoints.isNotBlank()) {
                chunkSummaries.add(mapped.keyPoints)
            }
            extractedTasks.addAll(mapped.tasks)
        }

        // Micro-task 3 (Tree-Reduce): Unify chunk summaries into a single coherent executive summary
        onProgress("✨ Unificando resumen ejecutivo...")
        val unifiedSummary = reduceSummaries(cleanTitle, chunkSummaries, combinedText, config)

        // Micro-task 4: Deduplicate action items cleanly
        val unifiedTasks = deduplicateTasks(extractedTasks)
        val actionItemsJson = tasksToJson(unifiedTasks)

        // Micro-task 5: Focused Mindmap synthesis from compact unified summary
        onProgress("🗺️ Construyendo mapa mental...")
        val mindmap = synthesizeMindmap(cleanTitle, unifiedSummary, config)

        // Micro-task 6: Concise tags from compact unified summary
        val tagsCsv = if (config.includeTags) {
            onProgress("🏷️ Generando etiquetas...")
            synthesizeTags(unifiedSummary, config)
        } else {
            ""
        }

        val diarizedJson = if (diarizedTurns.isNotEmpty()) turnsToJson(diarizedTurns) else ""

        return MicroTaskResult(
            summaryMarkdown = MarkdownUtils.sanitizeToMarkdown(unifiedSummary),
            actionItemsJson = actionItemsJson,
            mindmapMermaid = mindmap,
            tagsCsv = tagsCsv,
            diarizedJson = diarizedJson,
            chunkCount = chunks.size
        )
    }

    private fun extractVisualFacts(
        images: List<Pair<String, String>>,
        config: PipelineConfig
    ): String {
        val sys = "Eres un extractor visual preciso. Responde solo con viñetas en ${config.languageHint}."
        val prompt = "Describe de forma concisa todo texto visible, cifras, fechas, diagramas o puntos clave presentes en estas imágenes."
        return runSmallCall(
            systemPrompt = sys,
            userMessage = ChatMessage.userWithImages(prompt, images),
            fallbackText = prompt,
            timeoutMs = config.timeoutMs
        ).orEmpty().trim()
    }

    private fun diarizeChunk(chunk: String, config: PipelineConfig): List<DiarizedTurn> {
        val sys = "Separa intervenciones por hablante en texto plano. Usa exactamente líneas 'Hablante N: texto'."
        val user = "Formatea el siguiente fragmento indicando cambios de hablante (si solo hay uno, usa Hablante 1):\n\n$chunk"
        val raw = runSmallCall(sys, ChatMessage.user(user), user, config.timeoutMs)
        val parsed = if (!raw.isNullOrBlank()) parseSpeakerLines(raw) else emptyList()
        return parsed.ifEmpty {
            listOf(DiarizedTurn("Hablante 1", chunk.trim()))
        }
    }

    internal data class MappedChunk(val keyPoints: String, val tasks: List<ActionItem>)

    private fun mapChunk(
        chunk: String,
        partIndex: Int,
        totalParts: Int,
        config: PipelineConfig
    ): MappedChunk {
        val sys = """
            Extrae únicamente hechos y tareas del fragmento en ${config.languageHint}. Sé breve y exacto.
            Usa exactamente este formato de salida:
            PUNTOS:
            - punto clave 1
            - punto clave 2
            TAREAS:
            - tarea | responsable o vacío | plazo o vacío
            (Si no hay tareas escribe: NINGUNA)
        """.trimIndent()

        val user = "Fragmento $partIndex de $totalParts:\n\n$chunk"
        val raw = runSmallCall(sys, ChatMessage.user(user), user, config.timeoutMs)
        if (raw.isNullOrBlank()) {
            // Local deterministic fallback so a failed chunk never drops content
            val fallbackBullets = chunk.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(4)
                .joinToString("\n") { "- $it" }
            return MappedChunk(fallbackBullets, emptyList())
        }
        return parseMappedOutput(raw)
    }

    private fun reduceSummaries(
        title: String,
        chunkSummaries: List<String>,
        rawFallback: String,
        config: PipelineConfig
    ): String {
        val nonEmpty = chunkSummaries.map { it.trim() }.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return rawFallback.take(1500)

        // Tree-reduce if combined map bullets are still large for small context models
        var working = nonEmpty
        while (working.size > 1 && working.sumOf { it.length } > 3000) {
            val nextLevel = mutableListOf<String>()
            val batches = working.chunked(config.reduceBatchSize.coerceAtLeast(2))
            for (batch in batches) {
                val joined = batch.joinToString("\n\n")
                val sys = "Combina estas notas parciales en viñetas concisas en ${config.languageHint} sin perder fechas, decisiones ni nombres."
                val merged = runSmallCall(sys, ChatMessage.user(joined), joined, config.timeoutMs)
                nextLevel.add(merged?.takeIf { it.isNotBlank() } ?: joined)
            }
            working = nextLevel
        }

        val finalInput = working.joinToString("\n\n")
        val sys = """
            Eres un asistente ejecutivo. Unifica las notas en un resumen claro en Markdown en ${config.languageHint}:
            ### 🎯 Resumen Ejecutivo
            (2-4 líneas claras)

            ### 💡 Puntos Clave
            - viñetas concretas

            ### 🤝 Decisiones y Acuerdos
            - decisiones o N/A si no hubo
        """.trimIndent()
        val user = "Título: $title\n\nNotas extraídas:\n$finalInput"
        val unified = runSmallCall(sys, ChatMessage.user(user), user, config.timeoutMs)
        return unified?.takeIf { it.isNotBlank() } ?: "### 💡 Puntos Clave\n$finalInput"
    }

    private fun synthesizeMindmap(
        title: String,
        unifiedSummary: String,
        config: PipelineConfig
    ): String {
        val compact = unifiedSummary.take(1400)
        val sys = """
            Genera SOLO código Mermaid válido tipo mindmap, sin bloques ``` ni explicaciones.
            Ejemplo:
            mindmap
              root((Tema))
                Rama 1
                  Detalle A
                Rama 2
                  Detalle B
        """.trimIndent()
        val user = "Título: $title\nResumen:\n$compact"
        val raw = runSmallCall(sys, ChatMessage.user(user), user, config.timeoutMs)
            ?.replace("```mermaid", "")
            ?.replace("```", "")
            ?.trim()
        if (!raw.isNullOrBlank() && raw.contains("mindmap", ignoreCase = true)) {
            return raw
        }
        val bullets = unifiedSummary.lines()
            .map { it.trim().removePrefix("- ").removePrefix("* ").trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .take(6)
        return deterministicMindmap(title, bullets)
    }

    private fun synthesizeTags(unifiedSummary: String, config: PipelineConfig): String {
        val compact = unifiedSummary.take(1000)
        val sys = "Devuelve SOLO de 2 a 4 etiquetas cortas en ${config.languageHint} separadas por coma, sin # ni texto extra."
        val raw = runSmallCall(sys, ChatMessage.user(compact), compact, config.timeoutMs).orEmpty()
        val cleaned = raw.lines().firstOrNull().orEmpty()
            .replace("#", "")
            .split(",", ";")
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() && it.length <= 28 }
            .distinct()
            .take(4)
        return cleaned.joinToString(", ")
    }

    private fun runSmallCall(
        systemPrompt: String,
        userMessage: ChatMessage,
        fallbackText: String,
        timeoutMs: Int
    ): String? {
        val candidates = clientsForPrompt(systemPrompt).filter { it.isConfigured() }
        for (client in candidates) {
            try {
                val result = if (client.supportsToolCalling()) {
                    client.chat(
                        messages = listOf(ChatMessage.system(systemPrompt), userMessage),
                        jsonMode = false,
                        customReadTimeoutMs = timeoutMs
                    ).content
                } else {
                    client.ask("$systemPrompt\n\n$fallbackText")
                }
                if (!result.isNullOrBlank()) return result.trim()
            } catch (e: Exception) {
                LogBus.warn("SmallModelTaskPipeline: micro-task attempt failed on ${client::class.simpleName}: ${e.message}")
            }
        }
        return null
    }

    companion object {
        internal fun parseSpeakerLines(raw: String): List<DiarizedTurn> {
            val turns = mutableListOf<DiarizedTurn>()
            val linePattern = Regex("^(?:[-*]\\s*)?(?:\\*\\*)?([^:\\n]{2,32})(?:\\*\\*)?:\\s*(.+)$")
            for (rawLine in raw.lines()) {
                val line = rawLine.trim()
                if (line.isBlank()) continue
                val m = linePattern.matchEntire(line)
                if (m != null) {
                    val speaker = m.groupValues[1].trim()
                    val text = m.groupValues[2].trim()
                    if (text.isNotEmpty()) {
                        val last = turns.lastOrNull()
                        if (last != null && last.speaker.equals(speaker, ignoreCase = true)) {
                            turns[turns.lastIndex] = last.copy(text = "${last.text} $text")
                        } else {
                            turns.add(DiarizedTurn(speaker, text))
                        }
                    }
                } else if (turns.isNotEmpty()) {
                    val last = turns.last()
                    turns[turns.lastIndex] = last.copy(text = "${last.text} $line")
                } else {
                    turns.add(DiarizedTurn("Hablante 1", line))
                }
            }
            return turns
        }

        internal fun parseMappedOutput(raw: String): MappedChunk {
            val points = StringBuilder()
            val tasks = mutableListOf<ActionItem>()
            var section = "POINTS"

            for (rawLine in raw.lines()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val upper = line.uppercase()
                when {
                    upper.startsWith("PUNTOS") || upper.startsWith("RESUMEN") -> {
                        section = "POINTS"
                    }
                    upper.startsWith("TAREAS") || upper.startsWith("ACCIONES") -> {
                        section = "TASKS"
                    }
                    section == "TASKS" -> {
                        if (upper == "NINGUNA" || upper == "- NINGUNA" || upper == "N/A") continue
                        val clean = line.removePrefix("-").removePrefix("*").trim()
                        if (clean.isEmpty()) continue
                        val cols = clean.split("|").map { it.trim() }
                        val task = cols.getOrNull(0)?.takeIf { it.isNotBlank() } ?: continue
                        val owner = cols.getOrNull(1).orEmpty().takeUnless { it.equals("vacío", true) || it.equals("n/a", true) } ?: ""
                        val deadline = cols.getOrNull(2).orEmpty().takeUnless { it.equals("vacío", true) || it.equals("n/a", true) } ?: ""
                        tasks.add(ActionItem(task = task, owner = owner, deadline = deadline))
                    }
                    else -> {
                        val bullet = if (line.startsWith("-") || line.startsWith("*")) line else "- $line"
                        points.appendLine(bullet)
                    }
                }
            }
            return MappedChunk(points.toString().trim(), tasks)
        }

        internal fun deduplicateTasks(tasks: List<ActionItem>): List<ActionItem> {
            val seen = LinkedHashMap<String, ActionItem>()
            for (item in tasks) {
                val key = Normalizer.normalize(item.task, Normalizer.Form.NFD)
                    .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                    .lowercase()
                    .replace(Regex("[^\\p{L}\\p{N}\\s]"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (key.isEmpty()) continue
                val prev = seen[key]
                if (prev == null) {
                    seen[key] = item
                } else {
                    seen[key] = prev.copy(
                        owner = prev.owner.ifBlank { item.owner },
                        deadline = prev.deadline.ifBlank { item.deadline }
                    )
                }
            }
            return seen.values.toList()
        }

        internal fun tasksToJson(tasks: List<ActionItem>): String {
            val arr = JSONArray()
            for (t in tasks) {
                arr.put(
                    JSONObject()
                        .put("task", t.task)
                        .put("owner", t.owner)
                        .put("deadline", t.deadline)
                        .put("completed", t.completed)
                )
            }
            return arr.toString()
        }

        internal fun turnsToJson(turns: List<DiarizedTurn>): String {
            val arr = JSONArray()
            for (t in turns) {
                arr.put(
                    JSONObject()
                        .put("speaker", t.speaker)
                        .put("text", t.text)
                        .put("startMs", t.startMs)
                )
            }
            return arr.toString()
        }

        internal fun deterministicMindmap(title: String, bullets: List<String>): String {
            val safeTitle = title.replace("(", "").replace(")", "").ifBlank { "Resumen" }.take(36)
            return buildString {
                appendLine("mindmap")
                appendLine("  root(($safeTitle))")
                if (bullets.isEmpty()) {
                    appendLine("    Puntos clave")
                } else {
                    bullets.take(6).forEach { b ->
                        val clean = b.replace("(", "").replace(")", "").take(48)
                        appendLine("    $clean")
                    }
                }
            }.trimEnd()
        }
    }
}
