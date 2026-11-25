package com.myvu.client.ai

import android.content.Context
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import java.io.IOException

/**
 * Cliente para inferencia de voz a texto (STT) usando servidor local Whisper.
 */
class WhisperLocalClient(
    private val context: Context
) {

    @Throws(IOException::class)
    fun transcribe(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        language: String = Prefs.userLocale(context).language
    ): String {
        if (pcm.isEmpty()) {
            return ""
        }

        val regionalTag = Prefs.userLocale(context).toLanguageTag()
        LogBus.log("AI_WHISPER_LOCAL_START bytes=${pcm.size} rate=$sampleRate channels=$channels lang=$language regional=$regionalTag")

        try {
            return executeHttpLocalInference(pcm, sampleRate, channels, language)
        } catch (e: Throwable) {
            LogBus.error("AI_WHISPER_LOCAL_ERROR: ${e.message}", e)
            throw IOException("Error en inferencia local Whisper (${e.message}). Activando fallback.", e)
        }
    }

    @Throws(Exception::class)
    private fun executeHttpLocalInference(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        language: String
    ): String {
        val endpoint = Prefs.sttEndpoint(context, "local").ifBlank { DEFAULT_LOCAL_STT_ENDPOINT }
        val apiKey = Prefs.sttApiKey(context, "local")
        val model = Prefs.sttModel(context, "local").ifBlank { "whisper" }
        val ignoreSsl = Prefs.ignoreSsl(context)

        val client = OpenAiTranscriptionClient(
            endpoint = endpoint,
            model = model,
            apiKey = apiKey,
            serviceLabel = "Whisper Local STT",
            ignoreSsl = ignoreSsl,
            customLanguage = language
        )

        LogBus.log("AI_WHISPER_LOCAL_HTTP_ATTEMPT: Transcribiendo audio en servidor local Whisper ($endpoint)...")
        return client.transcribe(pcm, sampleRate, channels)
    }

    fun isConfigured(): Boolean = true

    companion object {
        const val DEFAULT_LOCAL_STT_ENDPOINT = "http://127.0.0.1:8181/v1/audio/transcriptions"
    }
}
