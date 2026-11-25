package com.myvu.client.ai

import android.content.Context
import com.myvu.client.ai.pipeline.TextChunker
import com.myvu.client.app.feature.HudMessageQueue
import com.myvu.client.core.LogBus

/**
 * Manages live and batch translation for the MYVU AR HUD.
 * Splits long text into sentence batches so small/local LLMs translate reliably
 * without dropping middle clauses, then unifies cleanly and paginates onto the HUD.
 */
class TranslationSession(context: Context?) {

    fun interface TranslationListener {
        fun onTranslationFrame(translatedText: String)
    }

    private val context: Context? = context?.applicationContext
    private val hudQueue = HudMessageQueue()
    private var active = false
    private var targetLanguage = "es"
    private var listener: TranslationListener? = null

    fun setListener(listener: TranslationListener?) {
        this.listener = listener
    }

    fun isActive(): Boolean = active

    fun targetLanguage(): String = targetLanguage

    fun start(targetLang: String?) {
        this.targetLanguage = targetLang?.trim()?.ifBlank { "es" } ?: "es"
        this.active = true
        LogBus.log("TranslationSession started (targetLang=$targetLanguage)")
    }

    /**
     * Splits [text] into sentence batches via [TextChunker.splitSentences], translates each batch
     * sequentially via [client] (passing a brief continuity hint for coherence across parts),
     * unifies the result, and pushes HUD frames into [onHudFrame].
     */
    @JvmOverloads
    fun translateAndPush(
        text: String,
        client: AiClient?,
        maxBatchChars: Int = DEFAULT_BATCH_CHARS,
        onHudFrame: (String) -> Unit
    ): String {
        val cleanInput = text.trim()
        if (cleanInput.isEmpty()) return ""

        val translated = if (client != null && client.isConfigured()) {
            val batches = TextChunker.splitSentences(cleanInput, maxChunkChars = maxBatchChars)
                .ifEmpty { listOf(cleanInput) }
            val translatedParts = ArrayList<String>(batches.size)
            var prevTail = ""
            for ((idx, batch) in batches.withIndex()) {
                val part = translateBatch(batch, idx, batches.size, prevTail, client)
                translatedParts.add(part)
                prevTail = part.takeLast(120)
            }
            translatedParts.joinToString(" ").replace(Regex("\\s+"), " ").trim().ifBlank { cleanInput }
        } else {
            cleanInput
        }

        hudQueue.enqueue(translated)
        while (hudQueue.hasNext()) {
            val frame = hudQueue.pollNext() ?: continue
            onHudFrame(frame)
            listener?.onTranslationFrame(frame)
        }
        return translated
    }

    private fun translateBatch(
        batch: String,
        index: Int,
        total: Int,
        previousTranslatedTail: String,
        client: AiClient
    ): String {
        return try {
            val contextHint = if (total > 1 && index > 0 && previousTranslatedTail.isNotBlank()) {
                "\nContexto previo ya traducido (NO repetir, solo mantener estilo/términos): \"$previousTranslatedTail\"\n"
            } else {
                ""
            }
            val prompt = "Translate the following text to $targetLanguage.$contextHint" +
                "Return ONLY the concise plain-text translation suitable for AR glasses HUD, with no explanations, quotes, or markdown:\n$batch"
            cleanTranslationOutput(client.ask(prompt)).ifBlank { batch }
        } catch (e: Exception) {
            LogBus.warn("TranslationSession: AI batch ${index + 1}/$total failed: ${e.message}")
            batch
        }
    }

    fun processAudioChunk(pcmData: ByteArray?, recognizedText: String?) {
        if (!active || recognizedText.isNullOrBlank()) return

        hudQueue.enqueue(recognizedText)
        while (hudQueue.hasNext()) {
            val textFrame = hudQueue.pollNext()
            if (textFrame != null) {
                listener?.onTranslationFrame(textFrame)
            }
        }
    }

    fun stop() {
        if (!active) return
        active = false
        hudQueue.clear()
        LogBus.log("TranslationSession stopped")
    }

    companion object {
        private const val DEFAULT_BATCH_CHARS = 420

        internal fun cleanTranslationOutput(raw: String): String {
            return raw.trim()
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
                .removeSurrounding("\"")
                .trim()
        }
    }
}
