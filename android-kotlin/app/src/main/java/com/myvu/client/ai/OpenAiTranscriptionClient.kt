package com.myvu.client.ai

import com.myvu.client.ai.pipeline.AudioChunker
import com.myvu.client.ai.pipeline.TranscriptMerger
import com.myvu.client.core.LogBus
import com.myvu.client.core.SslUtils
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.nio.charset.StandardCharsets

/**
 * Uploads audio to an OpenAI-compatible audio-transcription endpoint.
 * Automatically segments long PCM buffers or audio files into overlapping chunks
 * so small/local Whisper servers stay within memory & timeout limits, and merges
 * the resulting text cleanly without boundary word duplication.
 */
class OpenAiTranscriptionClient @JvmOverloads constructor(
    endpoint: String?,
    model: String?,
    apiKey: String?,
    private val serviceLabel: String,
    private val ignoreSsl: Boolean = false,
    private val customLanguage: String? = "es"
) {
    private val endpoint: String = endpoint?.trim() ?: ""
    private val model: String = model?.trim() ?: ""
    private val apiKey: String = apiKey?.trim() ?: ""

    fun isConfigured(): Boolean {
        return endpoint.isNotEmpty()
    }

    @Throws(IOException::class)
    @JvmOverloads
    fun transcribe(
        pcm: ByteArray,
        sampleRate: Int,
        channels: Int,
        onProgress: ((chunk: Int, total: Int) -> Unit)? = null
    ): String {
        if (!isConfigured()) {
            throw IOException("$serviceLabel is not fully configured")
        }
        if (pcm.size < MIN_PCM_BYTES) return ""

        val pcmChunks = AudioChunker.splitPcm(pcm, sampleRate, channels)
        if (pcmChunks.size <= 1) {
            return transcribeSinglePcm(pcm, sampleRate, channels)
        }

        LogBus.log("$serviceLabel: Chunked PCM STT (${pcmChunks.size} chunks, total=${pcm.size}B)")
        val transcripts = ArrayList<String>(pcmChunks.size)
        pcmChunks.forEachIndexed { idx, chunk ->
            onProgress?.invoke(idx + 1, pcmChunks.size)
            val part = transcribeSinglePcm(chunk, sampleRate, channels)
            if (part.isNotBlank()) transcripts.add(part)
        }
        return TranscriptMerger.merge(transcripts)
    }

    @Throws(IOException::class)
    private fun transcribeSinglePcm(pcm: ByteArray, sampleRate: Int, channels: Int): String {
        if (pcm.size < MIN_PCM_BYTES) return ""
        val wav = OpusStream.toWav(pcm, sampleRate, channels)
        return HttpRetry.execute(serviceLabel) {
            transcribeWithWriter { out ->
                writeFilePart(out, "file", "speech.wav", "audio/wav", wav)
            }
        }
    }

    @Throws(IOException::class)
    @JvmOverloads
    fun transcribeAudioFile(
        file: File,
        cacheDir: File? = file.parentFile,
        onProgress: ((chunk: Int, total: Int) -> Unit)? = null
    ): String {
        if (!isConfigured()) {
            throw IOException("$serviceLabel is not fully configured")
        }
        if (!file.exists() || file.length() == 0L) return ""

        val chunkFiles = cacheDir?.let { AudioChunker.decodeAndSplitFile(file, it) }
        if (!chunkFiles.isNullOrEmpty()) {
            LogBus.log("$serviceLabel: Chunked file STT (${chunkFiles.size} segments for ${file.name})")
            return try {
                val transcripts = ArrayList<String>(chunkFiles.size)
                chunkFiles.forEachIndexed { idx, chunkFile ->
                    onProgress?.invoke(idx + 1, chunkFiles.size)
                    val part = transcribeSingleAudioFile(chunkFile)
                    if (part.isNotBlank()) transcripts.add(part)
                }
                TranscriptMerger.merge(transcripts)
            } finally {
                chunkFiles.forEach { runCatching { it.delete() } }
            }
        }

        onProgress?.invoke(1, 1)
        return transcribeSingleAudioFile(file)
    }

    @Throws(IOException::class)
    private fun transcribeSingleAudioFile(file: File): String {
        val filename = file.name
        val contentType = when {
            filename.endsWith(".m4a", ignoreCase = true) -> "audio/m4a"
            filename.endsWith(".mp3", ignoreCase = true) -> "audio/mp3"
            filename.endsWith(".wav", ignoreCase = true) -> "audio/wav"
            filename.endsWith(".aac", ignoreCase = true) -> "audio/aac"
            else -> "audio/m4a"
        }
        return HttpRetry.execute(serviceLabel) {
            transcribeWithWriter { out ->
                writeFileStreamPart(out, "file", filename, contentType, file)
            }
        }
    }

    @Throws(IOException::class)
    private fun transcribeWithWriter(
        writeAudioPart: (DataOutputStream) -> Unit
    ): String {
        val url = HttpEndpoint.parse(endpoint, "$serviceLabel endpoint")
        val conn = url.openConnection() as HttpURLConnection
        if (ignoreSsl) {
            SslUtils.applySslBypass(conn)
        }
        try {
            conn.requestMethod = "POST"
            if (apiKey.isNotEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer $apiKey")
            }
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$BOUNDARY")
            val isLocal = endpoint.contains("127.0.0.1") || endpoint.contains("localhost") || endpoint.contains("10.0.0.") || endpoint.contains("192.168.")
            conn.connectTimeout = if (isLocal) LOCAL_CONNECT_TIMEOUT_MS else CONNECT_TIMEOUT_MS
            conn.readTimeout = if (isLocal) LOCAL_READ_TIMEOUT_MS else READ_TIMEOUT_MS
            conn.doOutput = true

            DataOutputStream(conn.outputStream).use { out ->
                writeAudioPart(out)
                if (model.isNotEmpty()) {
                    writeTextPart(out, "model", model)
                }
                val lang = customLanguage?.trim()?.ifBlank { "es" } ?: "es"
                writeTextPart(out, "language", lang)
                val promptHint = if (lang.startsWith("es", ignoreCase = true)) {
                    "Transcripción precisa de consultas, reuniones, notas, clima, mensajes, llamadas y recordatorios."
                } else {
                    "Accurate verbatim transcription of voice queries, meetings, notes, reminders, and commands."
                }
                writeTextPart(out, "prompt", promptHint)
                out.writeBytes("--$BOUNDARY--\r\n")
                out.flush()
            }

            val status = conn.responseCode
            val body = readAll(if (status >= 400) conn.errorStream else conn.inputStream)
            if (status >= 400) {
                throw HttpRetry.statusError(
                    status,
                    "$serviceLabel returned $status: ${body.substring(0, Math.min(500, body.length))}"
                )
            }
            return extractText(body)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val BOUNDARY = "----myvuclientboundary"
        private const val CONNECT_TIMEOUT_MS = 15000
        private const val READ_TIMEOUT_MS = 120000
        private const val LOCAL_CONNECT_TIMEOUT_MS = 8000
        private const val LOCAL_READ_TIMEOUT_MS = 180000
        private const val MIN_PCM_BYTES = 8000

        @Throws(IOException::class)
        private fun extractText(body: String): String {
            val trimmed = body.trim()
            if (trimmed.isEmpty()) return ""
            return try {
                val json = JSONObject(trimmed)
                val text = json.optString("text", json.optString("transcription", json.optString("result", "")))
                text.trim()
            } catch (e: JSONException) {
                if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                    trimmed
                } else {
                    ""
                }
            }
        }

        @Throws(IOException::class)
        private fun writeFilePart(
            out: DataOutputStream,
            name: String,
            filename: String,
            contentType: String,
            data: ByteArray
        ) {
            out.writeBytes("--$BOUNDARY\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$name\"; filename=\"$filename\"\r\n")
            out.writeBytes("Content-Type: $contentType\r\n\r\n")
            out.write(data)
            out.writeBytes("\r\n")
        }

        @Throws(IOException::class)
        private fun writeFileStreamPart(
            out: DataOutputStream,
            name: String,
            filename: String,
            contentType: String,
            file: File
        ) {
            out.writeBytes("--$BOUNDARY\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$name\"; filename=\"$filename\"\r\n")
            out.writeBytes("Content-Type: $contentType\r\n\r\n")
            FileInputStream(file).use { fis ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (fis.read(buffer).also { bytesRead = it } != -1) {
                    out.write(buffer, 0, bytesRead)
                }
            }
            out.writeBytes("\r\n")
        }

        @Throws(IOException::class)
        private fun writeTextPart(out: DataOutputStream, name: String, value: String) {
            out.writeBytes("--$BOUNDARY\r\n")
            out.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
            out.write(value.toByteArray(StandardCharsets.UTF_8))
            out.writeBytes("\r\n")
        }

        @Throws(IOException::class)
        private fun readAll(input: InputStream?): String {
            if (input == null) return ""
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var count: Int
            while (input.read(buf).also { count = it } > 0) out.write(buf, 0, count)
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }
}
