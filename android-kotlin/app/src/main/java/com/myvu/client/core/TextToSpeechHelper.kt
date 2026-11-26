package com.myvu.client.core

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.myvu.client.ai.pipeline.TextChunker
import java.util.Locale

/**
 * Text-to-Speech Engine for spoken responses and notifications via connected Bluetooth headphones or speaker.
 * Long texts are split into sentence chunks so Android TTS starts speaking immediately and never hits
 * engine length limits.
 */
object TextToSpeechHelper : TextToSpeech.OnInitListener {

    private const val MAX_CHUNK_CHARS = 240

    private var tts: TextToSpeech? = null
    private var appContext: Context? = null
    private var isInitialized = false
    private val lock = Any()
    private val pendingUtterances = mutableListOf<PendingUtterance>()
    private var utteranceSeq = 0L
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleShutdownRunnable = Runnable {
        val empty = synchronized(lock) { pendingUtterances.isEmpty() && duckedIds.isEmpty() }
        if (empty && !isSpeaking()) {
            LogBus.trace("TextToSpeechHelper -> Idle timeout (120s); shutting down TTS binder to save battery")
            shutdown()
        }
    }

    /** Utterances that hold a [SpeechAudioSession] reference. Removal is the only way to release, so each ends once. */
    private val duckedIds = mutableSetOf<String>()
    private val duckHoldDurations = mutableMapOf<String, Long>()
    /** uptime en que se llamó a speak() por id; solo para diagnóstico. Se limpia en finish(). */
    private val speakTimes = mutableMapOf<String, Long>()
    /** Utterances ya reintentadas tras un error de speak(); evita bucles de reinicio del motor. */
    private val retriedIds = mutableSetOf<String>()

    private class PendingUtterance(val id: String, val text: String)

    /** Engine callbacks for every utterance; extends hold on real start and restores when last ends. */
    internal val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            idleHandler.removeCallbacks(idleShutdownRunnable)
            if (utteranceId == null) return
            traceUtterance(utteranceId, "start")
            val holdMs = synchronized(lock) { duckHoldDurations[utteranceId] } ?: return
            SpeechAudioSession.extendHold(holdMs)
        }
        override fun onDone(utteranceId: String?) { traceUtterance(utteranceId, "done"); finish(utteranceId) }
        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) { traceUtterance(utteranceId, "error"); finish(utteranceId) }
        override fun onError(utteranceId: String?, errorCode: Int) { traceUtterance(utteranceId, "error=$errorCode"); finish(utteranceId) }
        override fun onStop(utteranceId: String?, interrupted: Boolean) { traceUtterance(utteranceId, "stop(interrupted=$interrupted)"); finish(utteranceId) }
    }

    /** Diagnóstico de `SpeechAudioSession hold expired`: deja ver si el engine emite onDone/onError/onStop. */
    private fun traceUtterance(id: String?, event: String) {
        if (id == null) return
        val spokenAt = synchronized(lock) { speakTimes[id] }
        val elapsed = if (spokenAt != null) " +${android.os.SystemClock.uptimeMillis() - spokenAt}ms" else ""
        LogBus.log("TextToSpeechHelper -> $id $event$elapsed")
    }

    private fun scheduleIdleShutdown() {
        idleHandler.removeCallbacks(idleShutdownRunnable)
        idleHandler.postDelayed(idleShutdownRunnable, IDLE_SHUTDOWN_MS)
    }

    fun isReady(): Boolean = isInitialized && tts != null

    /** True while an utterance is playing or queued. */
    fun isSpeaking(): Boolean = try {
        tts?.isSpeaking == true
    } catch (e: Exception) {
        false
    }

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    fun init(context: Context, onReady: (() -> Unit)? = null) {
        appContext = context.applicationContext
        if (tts == null) {
            tts = TextToSpeech(context.applicationContext, this)
        } else if (isInitialized) {
            onReady?.invoke()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val preferred = appContext?.let { Prefs.userLocale(it) } ?: Locale.forLanguageTag("es-CO")
            val result = tts?.setLanguage(preferred)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                val fallback = tts?.setLanguage(Locale.forLanguageTag("es-CO"))
                if (fallback == TextToSpeech.LANG_MISSING_DATA || fallback == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.forLanguageTag("es-ES"))
                }
            }
            tts?.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .build()
            )
            appContext?.let { tts?.setSpeechRate(Prefs.ttsSpeechRate(it)) }
            tts?.setPitch(1.0f)
            tts?.setOnUtteranceProgressListener(progressListener)
            isInitialized = true
            LogBus.log("TextToSpeechHelper -> TTS Engine initialized successfully")

            val queued = synchronized(lock) {
                pendingUtterances.toList().also { pendingUtterances.clear() }
            }
            queued.forEachIndexed { i, p ->
                playNow(p.id, p.text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD)
            }
        } else {
            LogBus.warn("TextToSpeechHelper -> Failed to initialize TTS engine (status: $status) -- will retry on next request")
            runCatching { tts?.shutdown() }
            tts = null
            isInitialized = false
            val dropped = synchronized(lock) {
                pendingUtterances.toList().also { pendingUtterances.clear() }
            }
            dropped.forEach { finish(it.id) }
        }
    }

    fun speak(
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        context: Context? = null,
        duck: Boolean = false,
    ) {
        if (text.isBlank()) return
        RecentSpeech.remember(text)

        if (tts == null) {
            val ctx = context ?: appContext
            if (ctx == null) {
                LogBus.warn("TextToSpeechHelper -> speak() before attach()/init(): dropped")
                return
            }
            init(ctx)
        }

        val chunks = if (text.length <= MAX_CHUNK_CHARS) {
            listOf(text)
        } else {
            TextChunker.splitSentences(text, MAX_CHUNK_CHARS).ifEmpty { listOf(text) }
        }

        chunks.forEachIndexed { idx, chunk ->
            val chunkQueueMode = if (idx == 0) queueMode else TextToSpeech.QUEUE_ADD
            val id = synchronized(lock) { "tts_${++utteranceSeq}" }
            if (duck) acquireDucking(id, chunk)

            if (!isInitialized || tts == null) {
                synchronized(lock) {
                    pendingUtterances.add(PendingUtterance(id, chunk))
                }
            } else {
                playNow(id, chunk, chunkQueueMode)
            }
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (e: Exception) {
            LogBus.warn("TextToSpeechHelper: stop failed: ${e.message}")
        }
        val stopped = synchronized(lock) {
            val pendingIds = pendingUtterances.map { it.id }.toSet()
            val ids = duckedIds.filter { it !in pendingIds }
            duckedIds.removeAll(ids.toSet())
            ids.forEach { duckHoldDurations.remove(it) }
            ids
        }
        repeat(stopped.size) { SpeechAudioSession.release() }
        scheduleIdleShutdown()
    }

    fun shutdown() {
        idleHandler.removeCallbacks(idleShutdownRunnable)
        try {
            tts?.stop()
            tts?.shutdown()
            tts = null
            isInitialized = false
        } catch (e: Exception) {
            LogBus.warn("TextToSpeechHelper: shutdown failed: ${e.message}")
        }
        val ids = synchronized(lock) {
            pendingUtterances.clear()
            duckHoldDurations.clear()
            speakTimes.clear()
            retriedIds.clear()
            duckedIds.toList().also { duckedIds.clear() }
        }
        repeat(ids.size) { SpeechAudioSession.release() }
    }

    private fun acquireDucking(id: String, text: String) {
        val app = appContext ?: return
        val words = text.trim().split(Regex("\\s+")).size
        val holdMs = words * WORD_MS + HOLD_MARGIN_MS
        synchronized(lock) {
            duckedIds.add(id)
            duckHoldDurations[id] = holdMs
        }
        SpeechAudioSession.acquire(app, holdMs = holdMs)
    }

    private fun playNow(id: String, text: String, queueMode: Int) {
        idleHandler.removeCallbacks(idleShutdownRunnable)
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
        }
        synchronized(lock) { speakTimes[id] = android.os.SystemClock.uptimeMillis() }
        val result = tts?.speak(com.myvu.client.core.locale.SpeechNormalizer.normalize(text), queueMode, params, id)
        if (result != TextToSpeech.SUCCESS) {
            LogBus.warn("TextToSpeechHelper -> speak returned $result")
            val ctx = appContext
            val firstFailure = synchronized(lock) { retriedIds.add(id) }
            if (firstFailure && ctx != null) {
                // Motor TTS caído (binder muerto/apagado): descartar la instancia, reiniciar y reencolar una vez.
                LogBus.log("TextToSpeechHelper -> restarting the TTS engine and retrying $id once")
                runCatching { tts?.shutdown() }
                tts = null
                isInitialized = false
                synchronized(lock) { pendingUtterances.add(PendingUtterance(id, text)) }
                init(ctx)
            } else {
                finish(id)
            }
        }
    }

    private fun finish(id: String?) {
        if (id == null) return
        val wasDucked = synchronized(lock) {
            speakTimes.remove(id)
            retriedIds.remove(id)
            duckHoldDurations.remove(id)
            duckedIds.remove(id)
        }
        if (wasDucked) SpeechAudioSession.release()
        val idleNow = synchronized(lock) { pendingUtterances.isEmpty() && duckedIds.isEmpty() }
        if (idleNow) scheduleIdleShutdown()
    }

    private const val WORD_MS = 450L
    private const val HOLD_MARGIN_MS = 3500L
    private const val IDLE_SHUTDOWN_MS = 120_000L
}
