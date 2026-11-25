package com.myvu.client.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.myvu.client.ai.pipeline.PipelineConfig
import com.myvu.client.ai.pipeline.SmallModelTaskPipeline
import com.myvu.client.ai.pipeline.TextChunker
import com.myvu.client.core.DocumentExtractor
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.database.AttachmentType
import com.myvu.client.database.TodoRepository
import com.myvu.client.database.VoiceRecording
import com.myvu.client.database.VoiceRecordingRepository
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MeetingAiProcessor(context: Context) {

    // Application context: the worker thread may still run after the owning Activity is destroyed.
    private val context: Context = context.applicationContext
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val repository = VoiceRecordingRepository(this.context)

    @Volatile
    private var released = false

    /** Stops the worker thread and drops pending UI callbacks. Call from the owner's onDestroy(). */
    fun release() {
        released = true
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
    }

    private fun postToUi(block: () -> Unit) {
        if (released) return
        mainHandler.post { if (!released) block() }
    }

    fun interface ProgressCallback {
        fun onProgress(stage: String)
    }

    fun interface CompletionCallback<T> {
        fun onResult(result: Result<T>)
    }

    private fun buildSttClient(): OpenAiTranscriptionClient {
        val sttProviderId = Prefs.sttProvider(context)
        val provider = SttProvider.fromId(sttProviderId)
        val apiKey = Prefs.sttApiKey(context, sttProviderId).ifBlank {
            Prefs.aiApiKey(context, "groq")
        }
        val model = Prefs.sttModel(context, sttProviderId).ifBlank {
            provider.defaultModel.ifBlank { "whisper-large-v3" }
        }
        val endpoint = Prefs.sttEndpoint(context, sttProviderId).ifBlank {
            provider.defaultEndpoint.ifBlank { "https://api.groq.com/openai/v1/audio/transcriptions" }
        }
        val ignoreSsl = Prefs.ignoreSsl(context)
        val lang = Prefs.userLocale(context).language.ifBlank { "es" }

        return OpenAiTranscriptionClient(
            endpoint = endpoint,
            model = model,
            apiKey = apiKey,
            serviceLabel = "STT-$sttProviderId",
            ignoreSsl = ignoreSsl,
            customLanguage = lang
        )
    }

    /**
     * Transcribes an audio file using the configured STT provider (Groq/Whisper, Local, or Cloud),
     * automatically splitting long recordings into overlapping chunks so small/local models succeed.
     */
    @JvmOverloads
    fun transcribeAudio(
        file: File,
        onProgress: ProgressCallback? = null,
        callback: CompletionCallback<String>
    ) {
        executor.execute {
            try {
                val client = buildSttClient()
                if (!client.isConfigured()) {
                    postToUi {
                        callback.onResult(
                            Result.failure(
                                IllegalStateException("Proveedor STT no configurado. Configura tu API Key o endpoint en Ajustes de IA.")
                            )
                        )
                    }
                    return@execute
                }

                LogBus.log("MeetingAiProcessor: Transcribing file ${file.name} (${file.length()}B)...")
                val transcript = client.transcribeAudioFile(
                    file = file,
                    cacheDir = context.cacheDir,
                    onProgress = { chunk, total ->
                        if (total > 1) {
                            postProgress(onProgress, "🎙️ Transcribiendo segmento $chunk/$total...")
                        } else {
                            postProgress(onProgress, "🎙️ Transcribiendo audio...")
                        }
                    }
                )
                LogBus.log("MeetingAiProcessor: Transcription completed (${transcript.length} chars)")

                postToUi {
                    callback.onResult(Result.success(transcript))
                }
            } catch (e: Exception) {
                LogBus.error("MeetingAiProcessor: STT Transcription failed", e)
                postToUi {
                    callback.onResult(Result.failure(e))
                }
            }
        }
    }

    /**
     * Full AI analysis pipeline decomposed into micro-tasks (Map -> Tree-Reduce -> Unify)
     * so small/local models process arbitrarily long meetings without truncation or JSON failures.
     */
    fun processFullMeeting(
        recordingId: Long,
        onProgress: ProgressCallback? = null,
        callback: CompletionCallback<VoiceRecording>
    ) {
        executor.execute {
            val recording = repository.getRecordingById(recordingId)
            if (recording == null) {
                postToUi {
                    callback.onResult(Result.failure(IllegalArgumentException("Grabación no encontrada ID=$recordingId")))
                }
                return@execute
            }

            try {
                // Step 1: Segmented STT Transcription if needed
                var rawTranscript = recording.rawTranscript
                if (rawTranscript.isBlank()) {
                    postProgress(onProgress, "🎙️ Preparando transcripción de audio...")
                    repository.updateStatus(recordingId, VoiceRecording.STATUS_TRANSCRIBING)

                    val audioFile = File(recording.audioPath)
                    if (!audioFile.exists() || audioFile.length() == 0L) {
                        throw IllegalStateException("El archivo de audio no existe o está vacío: ${recording.audioPath}")
                    }

                    val sttClient = buildSttClient()
                    if (!sttClient.isConfigured()) {
                        throw IllegalStateException("STT no configurado. Revisa la clave API o endpoint en Ajustes de IA.")
                    }

                    rawTranscript = sttClient.transcribeAudioFile(
                        file = audioFile,
                        cacheDir = context.cacheDir,
                        onProgress = { chunk, total ->
                            if (total > 1) {
                                postProgress(onProgress, "🎙️ Transcribiendo audio ($chunk/$total)...")
                            } else {
                                postProgress(onProgress, "🎙️ Transcribiendo audio...")
                            }
                        }
                    )
                    if (rawTranscript.isBlank()) {
                        throw IllegalStateException("No se detectó voz o la transcripción resultó vacía.")
                    }
                    recording.rawTranscript = rawTranscript
                }

                // Step 2: Micro-task pipeline (Visual extraction -> Diarization -> Map -> Reduce -> Mindmap -> Tags)
                repository.updateStatus(recordingId, VoiceRecording.STATUS_ANALYZING)

                val availableClients = buildClientsForPrompt("check")
                if (availableClients.isEmpty()) {
                    throw IllegalStateException("Ningún cliente de IA está configurado en Ajustes de IA.")
                }

                val attachments = recording.getAttachments()
                val attachmentsText = buildString {
                    if (attachments.isNotEmpty()) {
                        append("\n\n=== ARCHIVOS Y DOCUMENTOS ADJUNTOS ===\n")
                        for (att in attachments) {
                            append("📎 [${att.fileType.name}] ${att.fileName}:\n")
                            if (att.extractedText.isNotBlank()) {
                                append(att.extractedText).append("\n\n")
                            }
                        }
                    }
                }

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in attachments) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                val pipeline = SmallModelTaskPipeline { sysPrompt -> buildClientsForPrompt(sysPrompt) }
                val langHint = Prefs.userLocale(context).displayLanguage.ifBlank { "español" }
                val result = pipeline.analyze(
                    title = recording.title.ifBlank { "Reunión" },
                    text = "$rawTranscript$attachmentsText".trim(),
                    imagesBase64 = imagesList,
                    config = PipelineConfig(
                        chunkChars = 1800,
                        overlapChars = 120,
                        includeDiarization = true,
                        includeTags = true,
                        timeoutMs = BATCH_READ_TIMEOUT_MS,
                        languageHint = langHint
                    ),
                    onProgress = { stage -> postProgress(onProgress, stage) }
                )

                recording.diarizedTranscript = result.diarizedJson
                recording.summary = result.summaryMarkdown
                recording.actionItems = result.actionItemsJson
                recording.mindmapData = result.mindmapMermaid
                recording.tags = result.tagsCsv.ifBlank {
                    recording.tags.ifBlank { "reunión,notas" }
                }
                recording.status = VoiceRecording.STATUS_READY

                repository.updateRecording(recording)
                LogBus.log("MeetingAiProcessor: Micro-task meeting analysis saved for #${recording.id} (${result.chunkCount} chunks)")

                postToUi {
                    callback.onResult(Result.success(recording))
                }
            } catch (e: Exception) {
                LogBus.error("MeetingAiProcessor: Pipeline error", e)
                repository.updateStatus(recordingId, VoiceRecording.STATUS_ERROR)
                postToUi {
                    callback.onResult(Result.failure(e))
                }
            }
        }
    }

    /**
     * Ask a specific question grounded in this recording's summary, action items, attachments,
     * and the most relevant transcript segments so small models never hit context overflow.
     */
    fun askQuestionAboutRecording(
        recording: VoiceRecording,
        question: String,
        callback: CompletionCallback<String>
    ) {
        executor.execute {
            try {
                val attachments = recording.getAttachments()
                val attachmentsText = buildString {
                    if (attachments.isNotEmpty()) {
                        append("\n\n=== ARCHIVOS Y DOCUMENTOS ADJUNTOS ===\n")
                        for (att in attachments) {
                            append("📎 [${att.fileType.name}] ${att.fileName}:\n")
                            if (att.extractedText.isNotBlank()) {
                                append(att.extractedText.take(1200)).append("\n\n")
                            }
                        }
                    }
                }

                val imagesList = mutableListOf<Pair<String, String>>()
                for (att in attachments) {
                    if (att.fileType == AttachmentType.IMAGE) {
                        val encoded = DocumentExtractor.loadAndEncodeImageBase64(File(att.filePath))
                        if (encoded != null) imagesList.add(encoded)
                    }
                }

                val relevantTranscript = selectRelevantExcerpt(recording.rawTranscript, question, 2800)

                val systemPrompt = """
                    Eres un asistente inteligente que responde preguntas sobre una grabación de audio y sus documentos adjuntos.
                    Responde de forma clara, directa y estructurada en Markdown.

                    DATOS DE LA GRABACIÓN:
                    Título: ${recording.title}
                    Categoría: ${recording.category}

                    RESUMEN:
                    ${recording.summary}

                    TAREAS EXTRAÍDAS:
                    ${recording.actionItems}

                    FRAGMENTOS RELEVANTES DE LA TRANSCRIPCIÓN:
                    $relevantTranscript
                    $attachmentsText
                """.trimIndent()

                val clients = buildClientsForPrompt(systemPrompt)
                if (clients.isEmpty()) {
                    throw IllegalStateException("Ningún proveedor de IA configurado.")
                }

                var answer = ""
                var lastErr: Exception? = null
                for (client in clients) {
                    try {
                        answer = if (client.supportsToolCalling()) {
                            val fullUserPrompt = "Pregunta del usuario: $question"
                            val userMsg = if (imagesList.isNotEmpty()) {
                                ChatMessage.userWithImages(fullUserPrompt, imagesList)
                            } else {
                                ChatMessage.user(fullUserPrompt)
                            }
                            client.chat(listOf(ChatMessage.system(systemPrompt), userMsg)).content ?: ""
                        } else {
                            client.ask(question)
                        }
                        if (answer.isNotBlank()) break
                    } catch (e: Exception) {
                        lastErr = e
                        LogBus.warn("MeetingAiProcessor: Q&A failed on ${client::class.simpleName}: ${e.message}")
                    }
                }

                if (answer.isBlank() && lastErr != null) throw lastErr

                postToUi {
                    callback.onResult(Result.success(answer.trim()))
                }
            } catch (e: Exception) {
                LogBus.error("MeetingAiProcessor: Q&A failed", e)
                postToUi {
                    callback.onResult(Result.failure(e))
                }
            }
        }
    }

    /**
     * Exports action items from JSON directly into the App's TodoRepository.
     */
    fun exportActionItemsToTodos(actionItemsJson: String, listName: String = "Reuniones"): Int {
        if (actionItemsJson.isBlank()) return 0
        return try {
            val todoRepo = TodoRepository(context)
            val jsonArray = JSONArray(actionItemsJson)
            var count = 0
            for (i in 0 until jsonArray.length()) {
                val item = jsonArray.optJSONObject(i) ?: continue
                val task = item.optString("task", "").trim()
                if (task.isNotEmpty()) {
                    val owner = item.optString("owner", "").trim()
                    val deadline = item.optString("deadline", "").trim()
                    val extra = listOfNotNull(
                        if (owner.isNotBlank()) "Responsable: $owner" else null,
                        if (deadline.isNotBlank()) "Plazo: $deadline" else null
                    ).joinToString(" | ")

                    val fullTitle = if (extra.isNotBlank()) "$task ($extra)" else task
                    todoRepo.createTodo(listName = listName, title = fullTitle, tags = "voz,reunion")
                    count++
                }
            }
            LogBus.log("MeetingAiProcessor: Exported $count action items to Todos")
            count
        } catch (e: Exception) {
            LogBus.error("MeetingAiProcessor: Failed to export todos", e)
            0
        }
    }

    private fun postProgress(callback: ProgressCallback?, stage: String) {
        postToUi {
            callback?.onProgress(stage)
        }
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
        // Top keyword-matching chunks + opening chunk for framing
        scored.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.second }.thenBy { it.first })
            .take(3)
            .forEach { picked.add(it.first) }
        picked.add(0)

        return picked.sorted()
            .map { chunks[it] }
            .joinToString("\n\n---\n\n")
            .take(maxChars)
    }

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

    companion object {
        private const val BATCH_READ_TIMEOUT_MS = 120000
    }
}
