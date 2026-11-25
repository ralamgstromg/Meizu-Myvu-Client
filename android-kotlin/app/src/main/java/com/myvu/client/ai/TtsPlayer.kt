package com.myvu.client.ai

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.myvu.client.ai.pipeline.TextChunker
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.locale.SpeechNormalizer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Speaks the assistant's answer using either chunked streaming HTTP TTS
 * (synthesizing chunk i+1 while chunk i plays) or chunked Android system TTS.
 */
class TtsPlayer(private val context: Context) {

    private companion object {
        /** Max chars per queued system TTS utterance: about one or two spoken sentences. */
        const val SPEECH_CHUNK_CHARS = 220

        /** Max chars per HTTP TTS synthesis chunk so small/local TTS servers respond fast. */
        const val HTTP_CHUNK_CHARS = 340
    }

    fun interface Callback {
        fun onSpoken(success: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    private val network: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tts-network").apply {
            isDaemon = true
            setUncaughtExceptionHandler { t, e ->
                LogBus.error("Uncaught exception on thread ${t.name}", e)
            }
        }
    }
    private var tts: TextToSpeech? = null
    private var mediaPlayer: MediaPlayer? = null
    private var mediaFile: File? = null
    private var ready = false
    private var pending: Callback? = null
    private var pendingText: String? = null
    private var requestGeneration = 0
    private var callbackGeneration = 0
    private var activeCallbackGeneration = 0
    private var activeUtteranceId: String? = null
    private var activeFirstUtteranceId: String? = null
    private var activeChunkIds: Set<String> = emptySet()

    fun init() {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) {
                LogBus.warn("text-to-speech unavailable (status $status) -- will retry on next request")
                runCatching { tts?.shutdown() }
                tts = null
                pendingText = null
                flushPending(false)
                return@TextToSpeech
            }
            val userLoc = Prefs.userLocale(context)
            var result = tts?.setLanguage(userLoc) ?: TextToSpeech.LANG_NOT_SUPPORTED
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                result = tts?.setLanguage(Locale("es", "CO")) ?: TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                result = tts?.setLanguage(Locale("es")) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.getDefault())
                }
            }
            tts?.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            tts?.setSpeechRate(Prefs.ttsSpeechRate(context))
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId == activeFirstUtteranceId) {
                        LogBus.log("TTS_PLAYBACK_STARTED generation=$activeCallbackGeneration")
                    }
                }

                override fun onDone(utteranceId: String?) {
                    if (utteranceId != activeUtteranceId) return
                    LogBus.log("TTS_PLAYBACK_FINISHED generation=$activeCallbackGeneration success=true")
                    flushPending(true)
                }

                override fun onError(utteranceId: String?) {
                    if (utteranceId == null || utteranceId !in activeChunkIds) return
                    LogBus.warn("text-to-speech failed for $utteranceId")
                    LogBus.log("TTS_PLAYBACK_FINISHED generation=$activeCallbackGeneration success=false")
                    flushPending(false)
                }
            })
            if (pendingText != null) {
                val text = pendingText!!
                val callback = pending
                pendingText = null
                pending = null
                speak(text, callback)
            }
        }
    }

    /** [text] is raw answer text; it is normalized once, chunked into small sentences, and played sequentially. */
    fun speak(text: String, cb: Callback?) {
        com.myvu.client.core.RecentSpeech.remember(text)
        if (tts == null) {
            pendingText = text
            pending = cb
            init()
            return
        }

        stop(notify = false)
        pending = cb
        requestGeneration++
        callbackGeneration++
        val gen = requestGeneration
        val callbackGen = callbackGeneration
        activeCallbackGeneration = callbackGen

        val provider = Prefs.ttsProvider(context)
        if (provider != "system") {
            val endpoint = Prefs.ttsEndpoint(context)
            val apiKey = Prefs.ttsApiKey(context)
            val model = Prefs.ttsModel(context)
            val voice = Prefs.ttsVoice(context)
            if (endpoint.isNotEmpty()) {
                val normalized = SpeechNormalizer.normalize(text)
                val chunks = TextChunker.splitSentences(normalized, HTTP_CHUNK_CHARS).ifEmpty { listOf(normalized) }
                LogBus.log("synthesizing speech via HTTP TTS ($provider, ${chunks.size} chunks)...")
                val client = HttpTtsClient(endpoint, apiKey, model, voice, ignoreSsl = Prefs.ignoreSsl(context))
                speakHttpChunked(client, chunks, gen, callbackGen)
                return
            }
        }

        speakSystemTts(text)
    }

    private fun speakHttpChunked(
        client: HttpTtsClient,
        chunks: List<String>,
        gen: Int,
        callbackGen: Int
    ) {
        val readyAudio = ConcurrentHashMap<Int, ByteArray>()
        val failedChunk = ConcurrentHashMap<Int, Throwable>()
        val lock = Object()

        // Prefetch all chunks sequentially on the single HTTP network thread so chunk 0 starts
        // playing as soon as it arrives while chunks 1..N synthesize ahead of playback.
        network.execute {
            for (idx in chunks.indices) {
                if (gen != requestGeneration) break
                try {
                    val bytes = client.synthesize(chunks[idx])
                    readyAudio[idx] = bytes
                } catch (e: Throwable) {
                    failedChunk[idx] = e
                    synchronized(lock) { lock.notifyAll() }
                    break
                }
                synchronized(lock) { lock.notifyAll() }
            }
        }

        fun playIndex(idx: Int) {
            if (gen != requestGeneration) return
            if (idx >= chunks.size) {
                LogBus.log("TTS_PLAYBACK_FINISHED generation=$callbackGen success=true")
                flushPending(true)
                return
            }

            // Wait on background executor or dispatch immediately if already cached
            val cached = readyAudio.remove(idx)
            if (cached != null) {
                playWavChunk(cached, idx, chunks.size, gen, callbackGen) { ok ->
                    if (ok) playIndex(idx + 1)
                    else fallbackRemainingToSystem(chunks.subList(idx, chunks.size), gen)
                }
                return
            }

            val err = failedChunk[idx]
            if (err != null) {
                LogBus.warn("HTTP TTS chunk ${idx + 1}/${chunks.size} failed (${err.message}) -- falling back to system TTS")
                fallbackRemainingToSystem(chunks.subList(idx, chunks.size), gen)
                return
            }

            // Wait briefly off-main-thread for prefetch of chunk idx
            Thread {
                synchronized(lock) {
                    while (gen == requestGeneration && !readyAudio.containsKey(idx) && !failedChunk.containsKey(idx)) {
                        try {
                            lock.wait(250)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
                main.post {
                    if (gen != requestGeneration) return@post
                    val wav = readyAudio.remove(idx)
                    if (wav != null) {
                        playWavChunk(wav, idx, chunks.size, gen, callbackGen) { ok ->
                            if (ok) playIndex(idx + 1)
                            else fallbackRemainingToSystem(chunks.subList(idx, chunks.size), gen)
                        }
                    } else {
                        val failure = failedChunk[idx]
                        LogBus.warn("HTTP TTS failed on chunk ${idx + 1}/${chunks.size} (${failure?.message}) -- falling back to system TTS")
                        fallbackRemainingToSystem(chunks.subList(idx, chunks.size), gen)
                    }
                }
            }.start()
        }

        playIndex(0)
    }

    private fun fallbackRemainingToSystem(remaining: List<String>, gen: Int) {
        if (gen != requestGeneration || remaining.isEmpty()) return
        speakSystemTts(remaining.joinToString(" "), alreadyNormalized = true)
    }

    private fun playWavChunk(
        wav: ByteArray,
        chunkIdx: Int,
        totalChunks: Int,
        gen: Int,
        callbackGen: Int,
        onDone: (Boolean) -> Unit
    ) {
        if (gen != requestGeneration) return
        if (chunkIdx == 0) {
            LogBus.log("TTS_REQUEST_STARTED generation=$callbackGen chunks=$totalChunks provider=http")
        }
        try {
            cleanupMediaPlayer()
            val temp = File.createTempFile("tts_", ".wav", context.cacheDir)
            mediaFile = temp
            FileOutputStream(temp).use { out -> out.write(wav) }

            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(temp.absolutePath)
                setOnCompletionListener {
                    cleanupMediaPlayer()
                    onDone(true)
                }
                setOnErrorListener { _, what, extra ->
                    LogBus.warn("MediaPlayer error ($what, $extra) on chunk ${chunkIdx + 1}/$totalChunks")
                    cleanupMediaPlayer()
                    onDone(false)
                    true
                }
                prepare()
                start()
                if (chunkIdx == 0) {
                    LogBus.log("TTS_PLAYBACK_STARTED generation=$callbackGen")
                }
            }
        } catch (e: IOException) {
            LogBus.warn("could not play HTTP TTS audio chunk ${chunkIdx + 1}: ${e.message}")
            cleanupMediaPlayer()
            onDone(false)
        }
    }

    private fun speakSystemTts(rawText: String, alreadyNormalized: Boolean = false) {
        if (!ready) {
            if (tts != null) {
                LogBus.log("TTS engine not ready yet -- queued until initialization completes")
                pendingText = rawText
                return
            }
            LogBus.warn("TTS requested with no engine")
            flushPending(false)
            return
        }
        val text = if (alreadyNormalized) rawText else SpeechNormalizer.normalize(rawText)
        val generation = activeCallbackGeneration
        val chunks = TextChunker.splitSentences(text, SPEECH_CHUNK_CHARS).ifEmpty { listOf(text) }
        val ids = chunks.map { UUID.randomUUID().toString() }
        activeFirstUtteranceId = ids.first()
        activeUtteranceId = ids.last()
        activeChunkIds = ids.toSet()
        LogBus.log("TTS_REQUEST_STARTED generation=$generation textLength=${text.length} chunks=${chunks.size} provider=system")
        val params = android.os.Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
        }
        chunks.forEachIndexed { i, chunk ->
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val result = tts?.speak(chunk, mode, params, ids[i])
            if (result != TextToSpeech.SUCCESS) {
                LogBus.warn("tts.speak returned $result for chunk ${i + 1}/${chunks.size}")
                flushPending(false)
                return
            }
        }
    }

    private fun cleanupMediaPlayer() {
        mediaPlayer?.run {
            try {
                if (isPlaying) stop()
                reset()
                release()
            } catch (ignored: Exception) {
            }
        }
        mediaPlayer = null
        mediaFile?.run {
            try {
                delete()
            } catch (ignored: Exception) {
            }
        }
        mediaFile = null
    }

    fun stop(notify: Boolean = true) {
        requestGeneration++
        activeUtteranceId = null
        cleanupMediaPlayer()
        if (tts != null && ready) {
            try {
                tts?.stop()
            } catch (ignored: Exception) {
            }
        }
        if (notify) flushPending(false)
    }

    fun shutdown() {
        stop()
        if (tts != null) {
            try {
                tts?.shutdown()
            } catch (ignored: Exception) {
            }
            tts = null
            ready = false
        }
        network.shutdown()
    }

    private fun flushPending(success: Boolean) {
        main.post {
            val cb = pending
            pending = null
            cb?.onSpoken(success)
        }
    }
}
