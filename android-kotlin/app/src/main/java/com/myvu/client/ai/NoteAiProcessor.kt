package com.myvu.client.ai

import android.content.Context
import com.myvu.client.ai.pipeline.PipelineConfig
import com.myvu.client.ai.pipeline.SmallModelTaskPipeline
import com.myvu.client.ai.pipeline.TextChunker
import com.myvu.client.core.DocumentExtractor
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.database.Attachment
import com.myvu.client.database.AttachmentType
import com.myvu.client.database.Note
import com.myvu.client.database.NoteRepository
import com.myvu.client.database.Reminder
import com.myvu.client.database.ReminderRepository
import com.myvu.client.database.TodoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File

class NoteAiProcessor(private val context: Context) {

    private val noteRepo = NoteRepository(context)
    private val reminderRepo = ReminderRepository(context)
    private val todoRepo = TodoRepository(context)

    private fun buildClientsForPrompt(systemPrompt: String): List<AiClient> {
        val primaryId = Prefs.aiProvider(context)
        val orderedIds = listOf(primaryId, "groq", "openai", "claude", "nvidia", "local", "pocket_llm")
            .distinct()
        val clients = mutableListOf<AiClient>()
        for (providerId in orderedIds) {
            val provider = AiProvider.fromId(providerId)
            val key = Prefs.aiApiKey(context, providerId)
            val model = Prefs.aiModel(context, providerId).ifBlank { provider.defaultModel }
            val endpoint = Prefs.aiEndpoint(context, providerId)
            val client = provider.newClient(context, key, model, endpoint, systemPrompt)
            if (client.isConfigured()) {
                clients.add(client)
            }
        }
        return clients
    }

    private fun formatAttachmentsForPrompt(attachments: List<Attachment>): String {
        if (attachments.isEmpty()) return ""
        val sb = StringBuilder("\n\n=== ARCHIVOS Y DOCUMENTOS ADJUNTOS ===\n")
        for (att in attachments) {
            sb.append("📎 [${att.fileType.name}] ${att.fileName}:\n")
            if (att.extractedText.isNotBlank()) {
                sb.append(att.extractedText).append("\n\n")
            }
        }
        return sb.toString()
    }

    fun processNote(
        noteId: Long,
        onProgress: (String) -> Unit = {},
        callback: (Result<Note>) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val note = noteRepo.getById(noteId)
                if (note == null) {
                    callback(Result.failure(Exception("Nota #$noteId no encontrada")))
                    return@launch
                }

                val baseContent = if (note.title.isNotBlank()) "${note.title}\n\n${note.body}" else note.body
                val attachmentsText = formatAttachmentsForPrompt(note.getAttachments())
                val content = (baseContent + attachmentsText).trim()

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in note.getAttachments()) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                if (content.isBlank() && imagesList.isEmpty()) {
                    callback(Result.failure(Exception("La nota no tiene contenido para analizar")))
                    return@launch
                }

                if (buildClientsForPrompt("check").isEmpty()) {
                    callback(Result.failure(IllegalStateException("Proveedor de IA no configurado.")))
                    return@launch
                }

                val pipeline = SmallModelTaskPipeline { sysPrompt -> buildClientsForPrompt(sysPrompt) }
                val langHint = Prefs.userLocale(context).displayLanguage.ifBlank { "español" }
                val result = pipeline.analyze(
                    title = note.title.ifBlank { "Nota" },
                    text = content,
                    imagesBase64 = imagesList,
                    config = PipelineConfig(
                        chunkChars = 1800,
                        overlapChars = 120,
                        includeDiarization = false,
                        includeTags = true,
                        timeoutMs = BATCH_READ_TIMEOUT_MS,
                        languageHint = langHint
                    ),
                    onProgress = onProgress
                )

                note.summary = if (result.summaryMarkdown.isNotBlank()) result.summaryMarkdown else note.body
                note.actionItems = result.actionItemsJson
                note.mindmapData = result.mindmapMermaid
                if (note.tags.isBlank() && result.tagsCsv.isNotBlank()) {
                    note.tags = result.tagsCsv
                }
                noteRepo.update(note)

                LogBus.log("NoteAiProcessor -> Micro-task pipeline processed note #$noteId (${result.chunkCount} chunks)")
                callback(Result.success(note))
            } catch (e: Exception) {
                LogBus.error("NoteAiProcessor -> Error processing note #$noteId", e)
                callback(Result.failure(e))
            }
        }
    }

    fun processReminder(
        reminderId: Long,
        onProgress: (String) -> Unit = {},
        callback: (Result<Reminder>) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val reminder = reminderRepo.getReminder(reminderId)
                if (reminder == null) {
                    callback(Result.failure(Exception("Recordatorio #$reminderId no encontrado")))
                    return@launch
                }

                val baseContent = if (reminder.title.isNotBlank()) "${reminder.title}\n\n${reminder.body}" else reminder.body
                val attachmentsText = formatAttachmentsForPrompt(reminder.getAttachments())
                val content = "Fecha programada: ${reminder.formattedTriggerDate()}\n$baseContent$attachmentsText".trim()

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in reminder.getAttachments()) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                if (buildClientsForPrompt("check").isEmpty()) {
                    callback(Result.failure(IllegalStateException("Proveedor de IA no configurado.")))
                    return@launch
                }

                val pipeline = SmallModelTaskPipeline { sysPrompt -> buildClientsForPrompt(sysPrompt) }
                val langHint = Prefs.userLocale(context).displayLanguage.ifBlank { "español" }
                val result = pipeline.analyze(
                    title = reminder.title.ifBlank { "Recordatorio" },
                    text = content,
                    imagesBase64 = imagesList,
                    config = PipelineConfig(
                        chunkChars = 1600,
                        overlapChars = 100,
                        includeDiarization = false,
                        includeTags = false,
                        timeoutMs = BATCH_READ_TIMEOUT_MS,
                        languageHint = langHint
                    ),
                    onProgress = onProgress
                )

                reminder.summary = if (result.summaryMarkdown.isNotBlank()) result.summaryMarkdown else reminder.body
                reminder.actionItems = result.actionItemsJson
                reminder.mindmapData = result.mindmapMermaid
                reminderRepo.update(reminder)

                LogBus.log("NoteAiProcessor -> Micro-task pipeline processed reminder #$reminderId")
                callback(Result.success(reminder))
            } catch (e: Exception) {
                LogBus.error("NoteAiProcessor -> Error processing reminder #$reminderId", e)
                callback(Result.failure(e))
            }
        }
    }

    fun askQuestionAboutNote(
        note: Note,
        question: String,
        callback: (Result<String>) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val attachmentsText = formatAttachmentsForPrompt(note.getAttachments())
                val relevantBody = selectRelevantExcerpt("${note.body}\n$attachmentsText", question, 2600)
                val systemPrompt = "Eres un asistente inteligente para el usuario de las gafas inteligentes MEIZU MYVU. Tienes acceso al contenido de la nota y a los archivos/documentos adjuntos. Responde la pregunta con precisión usando formato Markdown."
                val prompt = """
                    === NOTA ===
                    Título: ${note.title}
                    Resumen: ${note.summary}
                    Tareas: ${note.actionItems}
                    Contenido relevante:
                    $relevantBody
                    ============

                    Pregunta del usuario: $question
                """.trimIndent()

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in note.getAttachments()) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                val answer = askWithFallback(systemPrompt, prompt, imagesList)
                callback(Result.success(answer.trim()))
            } catch (e: Exception) {
                LogBus.error("NoteAiProcessor -> askQuestionAboutNote failed", e)
                callback(Result.failure(e))
            }
        }
    }

    fun askQuestionAboutReminder(
        reminder: Reminder,
        question: String,
        callback: (Result<String>) -> Unit
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val attachmentsText = formatAttachmentsForPrompt(reminder.getAttachments())
                val relevantBody = selectRelevantExcerpt("${reminder.body}\n$attachmentsText", question, 2400)
                val systemPrompt = "Eres un asistente inteligente para el usuario de las gafas inteligentes MEIZU MYVU. Tienes acceso al recordatorio y a los documentos adjuntos. Responde la pregunta en formato Markdown."
                val prompt = """
                    === RECORDATORIO ===
                    Título: ${reminder.title}
                    Fecha: ${reminder.formattedTriggerDate()}
                    Resumen: ${reminder.summary}
                    Tareas: ${reminder.actionItems}
                    Detalle relevante:
                    $relevantBody
                    ====================

                    Pregunta del usuario: $question
                """.trimIndent()

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in reminder.getAttachments()) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                val answer = askWithFallback(systemPrompt, prompt, imagesList)
                callback(Result.success(answer.trim()))
            } catch (e: Exception) {
                LogBus.error("NoteAiProcessor -> askQuestionAboutReminder failed", e)
                callback(Result.failure(e))
            }
        }
    }

    private fun askWithFallback(
        systemPrompt: String,
        prompt: String,
        imagesList: List<Pair<String, String>>
    ): String {
        val clients = buildClientsForPrompt(systemPrompt)
        if (clients.isEmpty()) throw IllegalStateException("Ningún cliente de IA configurado.")
        var lastErr: Exception? = null
        for (client in clients) {
            try {
                val answer = if (client.supportsToolCalling()) {
                    val userMsg = if (imagesList.isNotEmpty()) {
                        ChatMessage.userWithImages(prompt, imagesList)
                    } else {
                        ChatMessage.user(prompt)
                    }
                    client.chat(listOf(ChatMessage.system(systemPrompt), userMsg)).content ?: ""
                } else {
                    client.ask(prompt)
                }
                if (answer.isNotBlank()) return answer
            } catch (e: Exception) {
                lastErr = e
                LogBus.warn("NoteAiProcessor: Q&A failed on ${client::class.simpleName}: ${e.message}")
            }
        }
        throw lastErr ?: IllegalStateException("No se obtuvo respuesta de la IA.")
    }

    private fun selectRelevantExcerpt(rawText: String, question: String, maxChars: Int): String {
        val clean = rawText.trim()
        if (clean.length <= maxChars) return clean
        val chunks = TextChunker.chunkText(clean, maxChunkChars = 900, overlapChars = 80)
        if (chunks.isEmpty()) return clean.take(maxChars)

        val keywords = question.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }
            .toSet()

        val scored = chunks.mapIndexed { idx, chunk ->
            val lower = chunk.lowercase()
            val hits = keywords.count { lower.contains(it) }
            Triple(idx, hits, chunk)
        }
        val picked = linkedSetOf<Int>()
        scored.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.second }.thenBy { it.first })
            .take(3)
            .forEach { picked.add(it.first) }
        picked.add(0)

        return picked.sorted()
            .map { chunks[it] }
            .joinToString("\n\n---\n\n")
            .take(maxChars)
    }

    fun exportActionItemsToTodos(actionItemsJson: String, defaultListName: String = "Notas"): Int {
        if (actionItemsJson.isBlank() || actionItemsJson == "[]") return 0
        var exported = 0
        try {
            val array = JSONArray(actionItemsJson)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val task = obj.optString("task", "")
                val owner = obj.optString("owner", "")
                val deadline = obj.optString("deadline", "")
                val fullTitle = buildString {
                    append(task)
                    if (owner.isNotBlank()) append(" (Resp: $owner)")
                    if (deadline.isNotBlank()) append(" [Vence: $deadline]")
                }
                if (task.isNotBlank()) {
                    todoRepo.createTodo(listName = defaultListName, title = fullTitle, tags = "nota,ia")
                    exported++
                }
            }
        } catch (e: Exception) {
            LogBus.error("NoteAiProcessor -> Error exporting action items to todos", e)
        }
        return exported
    }

    companion object {
        private const val BATCH_READ_TIMEOUT_MS = 120000
    }
}
