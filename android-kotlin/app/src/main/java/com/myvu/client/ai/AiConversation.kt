package com.myvu.client.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.myvu.client.app.feature.AiProtocol
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.data.UserProfileAnalyzer
import com.myvu.client.database.ReminderRepository
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The AI assistant, driven by the GLASSES' microphone.
 */
class AiConversation(
    context: Context,
    private val sender: Sender
) {

    private var whisperClientFactory: ((Context) -> WhisperLocalClient)? = null

    constructor(
        context: Context,
        sender: Sender,
        whisperClientFactory: ((Context) -> WhisperLocalClient)?
    ) : this(context, sender) {
        this.whisperClientFactory = whisperClientFactory
    }

    fun interface Sender {
        fun send(actionJson: String, targetPkg: String, sourcePkg: String)
    }

    private val context: Context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ai-worker").apply {
            isDaemon = true
            setUncaughtExceptionHandler { t, e ->
                LogBus.error("Uncaught exception on thread ${t.name}", e)
            }
        }
    }
    private val mic = GlassesMicStream()
    private val decoder = OpusDecoderStream()
    private val androidSpeech: AndroidSpeechEngine = AndroidSpeechRecognizer(this.context)
    private var nativeSpeechSessionId: String? = null

    private val usesAndroidSpeech: Boolean
        get() = Prefs.useAndroidStt(context) || Prefs.rawSttProvider(context) == "android"
    private val tts = TtsPlayer(this.context)
    private val responseDelivery = AiResponseDelivery(
        sender = ::send,
        tts = object : AiResponseDelivery.Speaker {
            override fun speak(text: String, callback: (Boolean) -> Unit) {
                tts.speak(text, TtsPlayer.Callback(callback))
            }

            override fun stop() {
                tts.stop()
            }
        },
        isSessionActive = { id -> active && id == sessionId },
        onFinished = { _ ->
            if (textMode || !SPOKEN_FOLLOW_UP_TURNS) finish() else nextTurn()
        },
        modeProvider = { AiResponseMode.fromId(Prefs.aiResponseMode(this.context)) },
        // A pending confirmation prompt must show the full recipient and message on the HUD.
        condenseVisualWhenSpoken = {
            condenseHudWhenSpoken && Prefs.hudCondensedAnswers(this.context) && !SensitiveActionGate.hasPending()
        },
        onVisualCondensed = { full -> HudAnswerPager.open(full) }
    )

    /**
     * Set by the glasses connection: the sender targets a small HUD, so a spoken answer
     * shows only a summary there. Off for other senders (e.g. ChatEngineService stores
     * the full answer it intercepts).
     */
    @Volatile
    var condenseHudWhenSpoken: Boolean = false
    private val actionExecutor = PhoneActionExecutor(this.context)
    private val audio: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ai-audio").apply {
            isDaemon = true
            setUncaughtExceptionHandler { t, e ->
                LogBus.error("Uncaught exception on thread ${t.name}", e)
            }
        }
    }

    @Volatile
    private var lastSpeechAt: Long = 0
    @Volatile
    private var decoding: Boolean = false
    @Volatile
    private var peakEnergy: Double = 0.0
    @Volatile
    private var decodedBytes: Int = 0
    @Volatile
    private var noiseFloor: Double = 0.0
    @Volatile
    private var noiseChunks: Int = 0
    @Volatile
    private var loudStreak: Int = 0
    @Volatile
    private var speechThreshold: Double = SPEECH_ENERGY

    @Volatile
    private var active: Boolean = false
        set(value) {
            field = value
            isConversationActive = value
        }
    private var sessionId: String = ""
    private var turnCount: Int = 0
    private var stopRequested: Boolean = false
    private var speechStarted: Boolean = false
    private var lastTriggerAt: Long = 0
    private var textMode: Boolean = false
    private var pendingWeatherResponse = false
    private var pendingExternalSearchResponse = false

    private val silenceTimeout = Runnable { endUtterance() }
    private val utteranceCap = Runnable {
        LogBus.log("AI: utterance hit the length cap")
        endUtterance()
    }
    private val silenceWatchdog = object : Runnable {
        override fun run() {
            if (!active || !decoding) return
            val now = System.currentTimeMillis()
            if (speechStarted && lastSpeechAt > 0 && (now - lastSpeechAt > SILENCE_HOLD_MS)) {
                LogBus.log("AI: silence detected post-utterance ($SILENCE_HOLD_MS ms)")
                decoding = false
                endUtterance(forceGlassesAudio = true)
                return
            }
            main.postDelayed(this, 200L)
        }
    }

    fun isActive(): Boolean = active

    fun onTrigger(triggerCode: Int) {
        main.post {
            val now = System.currentTimeMillis()
            if (now - lastTriggerAt < DUPLICATE_TRIGGER_MS) {
                LogBus.trace("AI trigger ignored -- duplicate of the last press")
                return@post
            }
            lastTriggerAt = now

            if (active) {
                LogBus.log("AI: new press while a turn was open -- restarting")
                abandon()
            }
            begin(triggerCode)
        }
    }

    fun onPageClosed() {
        main.post {
            if (!active) return@post
            stopRequested = true
            LogBus.trace("AI page closed -- will end after this turn")
        }
    }

    fun onAudioFrame(relayBody: ByteArray): Boolean {
        if (!mic.offer(relayBody)) return false
        if (!mic.isCapturing()) return true

        val frames = ArrayList(mic.justAddedFrames())
        if (frames.isEmpty()) return true

        for (f in frames) {
            f.retain()
        }

        audio.execute {
            try {
                for (frame in frames) {
                    if (!decoding) return@execute
                    decoder.feed(frame.buffer(), frame.length) { pcmChunk, length ->
                        decodedBytes += length
                        val level = OpusDecoderStream.energy(pcmChunk)
                        if (level > peakEnergy) peakEnergy = level
                        consume(level)
                    }
                }
            } finally {
                for (f in frames) {
                    f.release()
                }
            }
        }
        return true
    }

    private fun consume(level: Double) {
        if (noiseChunks < NOISE_CALIBRATION_CHUNKS) {
            if (level < speechThreshold) {
                loudStreak = 0
                noiseChunks++
                noiseFloor = ((noiseFloor * (noiseChunks - 1)) + level) / noiseChunks
                speechThreshold = Math.max(SPEECH_ENERGY, noiseFloor * SPEECH_OVER_NOISE)
                if (noiseChunks == NOISE_CALIBRATION_CHUNKS) {
                    LogBus.trace(
                        String.format(
                            Locale.US,
                            "AI: noise floor %.0f, speech threshold %.0f",
                            noiseFloor, speechThreshold
                        )
                    )
                }
                return
            }
            if (++loudStreak < CALIBRATION_LOUD_STREAK) return
            noiseChunks = NOISE_CALIBRATION_CHUNKS
            LogBus.trace(
                String.format(
                    Locale.US,
                    "AI: speech before calibration finished -- floor %.0f, threshold %.0f",
                    noiseFloor, speechThreshold
                )
            )
        }

        val dynamicSpeechThreshold = if (speechStarted && peakEnergy > SPEECH_ENERGY * 2.0) {
            Math.max(speechThreshold, peakEnergy * 0.22)
        } else {
            speechThreshold
        }

        if (level >= dynamicSpeechThreshold) {
            lastSpeechAt = System.currentTimeMillis()
            if (!speechStarted) {
                speechStarted = true
                main.post {
                    if (!active) return@post
                    main.removeCallbacks(silenceTimeout)
                    send(AiProtocol.vadStart(sessionId))
                    LogBus.log("AI: speech detected")
                }
            }
        } else {
            if (!speechStarted && noiseChunks >= NOISE_CALIBRATION_CHUNKS) {
                noiseFloor = (noiseFloor * 0.95) + (level * 0.05)
                speechThreshold = Math.min(MAX_SPEECH_THRESHOLD, Math.max(SPEECH_ENERGY, noiseFloor * SPEECH_OVER_NOISE))
            }
            if (speechStarted && System.currentTimeMillis() - lastSpeechAt > SILENCE_HOLD_MS) {
                decoding = false
                main.post { endUtterance(forceGlassesAudio = true) }
            }
        }
    }

    private fun begin(triggerCode: Int) {
        active = true
        stopRequested = false
        textMode = false
        turnCount = 0
        send(AiProtocol.assistantConfig(Prefs.voiceWakeupEnabled(context), com.myvu.client.service.BluetoothDeviceManager.getInstance(context).isActiveListeningEnabledBlocking()))
        prepareTts()
        startListening(if (triggerCode == AiProtocol.CODE_START_VR_REQ) "button" else "wake word")
    }

    private fun startListening(why: String) {
        sessionId = UUID.randomUUID().toString()
        speechStarted = false
        lastSpeechAt = 0
        peakEnergy = 0.0
        decodedBytes = 0
        noiseFloor = 0.0
        noiseChunks = 0
        loudStreak = 0
        speechThreshold = SPEECH_ENERGY
        try {
            decoder.start()
            decoding = true
        } catch (e: Exception) {
            LogBus.error("could not start the Opus decoder", e)
        }
        mic.start()

        val isGlassesTrigger = why == "button"
        // Si el usuario activó desde las gafas (botón físico/touch), el audio viene del micrófono
        // de las gafas vía stream Opus. Omitir AndroidSpeechRecognizer para evitar capturar audio
        // del teléfono en el bolsillo y retrasos de 8 segundos por errores de STT local.
        if (usesAndroidSpeech && !isGlassesTrigger) {
            nativeSpeechSessionId = sessionId
            val started = androidSpeech.start(
                Prefs.userLocale(context).toLanguageTag(),
                onPartial = { text ->
                    if (active && nativeSpeechSessionId == sessionId) {
                        sendNativePartial(sessionId, text)
                    }
                },
                onResult = { text ->
                    if (active && nativeSpeechSessionId == sessionId) onTranscript(text)
                },
                onError = { code, message ->
                    if (active && nativeSpeechSessionId == sessionId) {
                        LogBus.warn("AI native STT failed (code=$code): $message. Conmutando a streaming de audio de gafas...")
                        // Fallback: si hay audio capturado de las gafas, procesar con STT API
                        if (mic.isCapturing() && (speechStarted || mic.packetCount() > 0)) {
                            endUtterance(forceGlassesAudio = true)
                        } else {
                            finish()
                        }
                    }
                }
            )
            if (!started) {
                LogBus.warn("AI native STT could not start, continuing with glasses microphone")
            }
        }

        send(AiProtocol.sessionAck(sessionId))
        LogBus.log("AI listening ($why)")

        main.removeCallbacks(silenceTimeout)
        main.postDelayed(silenceTimeout, NO_SPEECH_TIMEOUT_MS)
        main.removeCallbacks(utteranceCap)
        main.postDelayed(utteranceCap, MAX_UTTERANCE_MS)
        main.removeCallbacks(silenceWatchdog)
        main.postDelayed(silenceWatchdog, 200L)
    }

    private fun endUtterance(forceGlassesAudio: Boolean = false) {
        val hasGlassesAudio = mic.isCapturing() && (speechStarted || mic.packetCount() > 0)
        if (usesAndroidSpeech && !forceGlassesAudio && !hasGlassesAudio) {
            if (active) androidSpeech.stop()
            return
        }
        if (usesAndroidSpeech && active) {
            androidSpeech.stop()
        }
        if (!active || !mic.isCapturing()) return
        main.removeCallbacks(silenceTimeout)
        main.removeCallbacks(utteranceCap)
        main.removeCallbacks(silenceWatchdog)
        mic.stop()
        decoding = false

        if (!speechStarted) {
            LogBus.warn(
                String.format(
                    Locale.US,
                    "AI: no speech heard -- %d packets in (%d unreadable), sizes %s, " +
                        "%d bytes decoded (%dms), peak energy %.0f vs threshold %.0f",
                    mic.packetCount(), mic.rejectedCount(), mic.observedSizes(),
                    decodedBytes,
                    decodedBytes / 2 * 1000 / Math.max(1, decoder.sampleRate()),
                    peakEnergy, speechThreshold
                )
            )
            finish()
            return
        }
        send(AiProtocol.vadEnd(sessionId))

        decoder.finish()
        val pcm = decoder.allPcm()
        decoder.stop()
        LogBus.log(
            "captured ${pcm.size / 2} samples (${pcm.size / 2 * 1000 / Math.max(1, decoder.sampleRate())}ms @ ${decoder.sampleRate()}Hz) from ${mic.packetCount()} Opus packets"
        )
        if (pcm.isEmpty()) {
            LogBus.log("AI: no audio decoded -- ending")
            finish()
            return
        }

        val targetPcm: ByteArray
        val targetSampleRate: Int
        if (decoder.sampleRate() == 48000) {
            targetPcm = downsample48kTo16k(pcm)
            targetSampleRate = 16000
            LogBus.log("AI: Resampled PCM 48000Hz -> 16000Hz (${pcm.size} B -> ${targetPcm.size} B)")
        } else {
            targetPcm = pcm
            targetSampleRate = decoder.sampleRate()
        }

        transcribe(targetPcm, targetSampleRate, decoder.channels())
    }

    private fun downsample48kTo16k(pcm: ByteArray): ByteArray {
        return AudioOptimizer.optimize48kTo16k(pcm)
    }

    private fun transcribe(pcm: ByteArray, sampleRate: Int, channels: Int) {
        val sttProviderId = Prefs.sttProvider(context)
        transcribeWithApi(pcm, sampleRate, channels, sttProviderId)
    }

    private fun transcribeWithApi(pcm: ByteArray, sampleRate: Int, channels: Int, preferredProvider: String) {
        var sttProviderId = preferredProvider
        if ("android" == sttProviderId || "on_device" == sttProviderId) {
            sttProviderId = if (Prefs.sttApiKey(context, "groq").isNotEmpty()) "groq" else "local"
        }
        val apiKey = Prefs.sttApiKey(context, sttProviderId)
        val storedModel = Prefs.sttModel(context, sttProviderId).trim()
        val model = if (storedModel.isEmpty()) {
            if ("groq" == sttProviderId) "whisper-large-v3-turbo" else "whisper"
        } else {
            storedModel
        }
        val storedEndpoint = Prefs.sttEndpoint(context, sttProviderId).trim()
        val endpoint = if (storedEndpoint.isEmpty()) {
            when (sttProviderId) {
                "groq" -> "https://api.groq.com/openai/v1/audio/transcriptions"
                "whisper_cpp" -> Prefs.DEFAULT_WHISPER_CPP_STT_ENDPOINT
                else -> Prefs.DEFAULT_LOCAL_STT_ENDPOINT
            }
        } else {
            storedEndpoint
        }
        val client = OpenAiTranscriptionClient(
            endpoint, model, apiKey, sttProviderId, Prefs.ignoreSsl(context), Prefs.sttLanguage(context)
        )
        if (!client.isConfigured()) {
            LogBus.warn("STT ($sttProviderId) no configurado para transcribir el audio de las gafas.")
            finish()
            return
        }
        worker.execute {
            val text = try {
                client.transcribe(pcm, sampleRate, channels)
            } catch (e: Exception) {
                LogBus.error("could not transcribe the glasses audio", e)
                main.post { finish() }
                return@execute
            }
            main.post { onTranscript(text) }
        }
    }

    private fun sendNativePartial(nativeSessionId: String, text: String) {
        if (!active || nativeSpeechSessionId != nativeSessionId || text.isBlank()) return
        send(AiProtocol.asrResult(nativeSessionId, text.trim(), false))
    }

    private fun onTranscript(text: String?) {
        if (!active) return
        if (text.isNullOrBlank()) {
            LogBus.log("AI: nothing understood -- ending the conversation")
            finish()
            return
        }
        if (isStopPhrase(text)) {
            LogBus.log("AI: stop phrase heard (\"${text.trim()}\")")
            finish()
            return
        }

        var cleanText = text.trim()
        if (cleanText.contains("ACTION:", ignoreCase = true) || cleanText.startsWith("{")) {
            cleanText = cleanText.replace(Regex("(?i)ACTION:[A-Z0-9_-]+(=|:)?(\\{.*?\\}|[^\\n]+)?"), "").trim()
            cleanText = cleanText.replace(Regex("\\{.*?\\}"), "").trim()
        }
        if (cleanText.isBlank()) {
            cleanText = text.trim()
        }

        LogBus.log("AI heard: $cleanText")
        askAi(cleanText)
        sendGrowingCaption(cleanText, 0)
    }

    private fun sendGrowingCaption(text: String, wordIndex: Int) {
        if (!active) return
        val words = text.split(Regex("\\s+"))

        if (wordIndex >= words.size) {
            send(AiProtocol.asrResult(sessionId, text, true))
            send(AiProtocol.vrState(AiProtocol.VR_PROCESSION))
            send(AiProtocol.chatQuery(sessionId, text))
            return
        }

        val partial = StringBuilder()
        for (i in 0..wordIndex) {
            if (i > 0) partial.append(' ')
            partial.append(words[i])
        }
        send(AiProtocol.asrResult(sessionId, partial.toString(), false))

        main.postDelayed({
            sendGrowingCaption(text, wordIndex + 1)
        }, CAPTION_WORD_MS)
    }

    private val memory = ConversationMemory()

    private fun buildContextPayload(): String {
        val locale = Prefs.userLocale(context)
        val sdf = SimpleDateFormat("EEEE, d 'de' MMMM 'de' yyyy, HH:mm", locale)
        val currentDateTime = sdf.format(Date()).replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
        val conn = MyvuService.activeConnection()
        val batteryInfo = if (conn?.state == ConnectionState.READY) {
            val batt = conn.glassesInfo()?.battery?.takeIf { it > 0 } ?: 85
            "Gafas AR MYVU Conectadas (Batería: $batt%)"
        } else {
            "Gafas AR Desconectadas"
        }

        val reminderRepo = ReminderRepository(context)
        val upcoming = reminderRepo.getPendingReminders()
            .filter { it.triggerAt > System.currentTimeMillis() }
            .take(2)
            .joinToString("; ") {
                val text = it.title.ifBlank { it.body }
                "$text a las ${SimpleDateFormat("HH:mm", locale).format(Date(it.triggerAt))}"
            }

        val fullContext = runBlocking { UserProfileAnalyzer.getInstance(context).buildFullPromptContext(recentLimit = 5) }
        return fullContext + memory.render() + "[Contexto del Sistema: $currentDateTime | $batteryInfo | Próximos recordatorios: ${upcoming.ifEmpty { "Ninguno" }}]\n"
    }

    private val voiceRouter: VoiceActionRouter = VoiceActionRouter(context, actionExecutor)

    @Volatile private var lastQuestion: String = ""

    private fun buildCandidateClients(primary: AiProvider, basePrompt: String): List<Pair<AiProvider, AiClient>> {
        val list = mutableListOf<Pair<AiProvider, AiClient>>()
        val ordered = listOf(primary) + AiProvider.entries.filter { it != primary }
        for (p in ordered) {
            val key = Prefs.aiApiKey(context, p.id)
            val model = Prefs.aiModel(context, p.id)
            val endpoint = Prefs.aiEndpoint(context, p.id)
            var candidate = p.newClient(context, key, model, endpoint, basePrompt)
            if (!candidate.supportsToolCalling()) {
                val legacyPrompt = basePrompt + com.myvu.client.skills.SkillRegistry.buildSystemPromptAddendum()
                candidate = p.newClient(context, key, model, endpoint, legacyPrompt)
            }
            if (candidate.isConfigured()) {
                list.add(p to candidate)
            }
        }
        return list
    }

    private fun askAi(question: String) {
        lastQuestion = question
        UserProfileAnalyzer.getInstance(context).recordMessage(
            sessionId = sessionId,
            direction = "USER",
            content = question,
            mediaType = if (textMode) "TEXT" else "VOICE"
        )
        // A sensitive action the model asked for last turn runs only on the user's confirmation.
        val confirmed = SensitiveActionGate.resolve(question)
        if (confirmed != null) {
            val turnSessionId = sessionId
            worker.execute {
                val msg = try {
                    kotlinx.coroutines.runBlocking { confirmed() }
                } catch (e: Exception) {
                    LogBus.error("AI: confirmed action failed", e)
                    "No pude ejecutar la acción confirmada."
                }
                main.post {
                    if (!active || turnSessionId != sessionId) return@post
                    deliverFinal(msg, AiResponse.Source.AI)
                }
            }
            return
        }
        val route = voiceRouter.tryRoute(question)
        if (route.handled) {
            if (route.isAsyncWeather) {
                pendingWeatherResponse = true
                actionExecutor.queryWeather { text, success ->
                    main.post {
                        if (!active || !pendingWeatherResponse) return@post
                        pendingWeatherResponse = false
                        deliverFinal(text, if (success) AiResponse.Source.WEATHER else AiResponse.Source.ERROR)
                    }
                }
                return
            }
            if (route.isAsyncExternalSearch) {
                pendingExternalSearchResponse = true
                val q = route.searchQuery.ifBlank { question }
                LogBus.log("AI_EXTERNAL_SEARCH_FASTPATH sessionId=$sessionId query='$q'")
                ExternalInfoService.search(q) { text, success ->
                    main.post {
                        if (!active || !pendingExternalSearchResponse) return@post
                        pendingExternalSearchResponse = false
                        deliverFinal(text, if (success) AiResponse.Source.AI else AiResponse.Source.ERROR)
                    }
                }
                return
            }
            deliverFinal(route.responseText, route.source)
            return
        }

        val aiProviderId = Prefs.aiProvider(context)
        val primaryProvider = AiProvider.fromId(aiProviderId)
        val basePrompt = Prefs.systemPrompt(context)
        val candidates = buildCandidateClients(primaryProvider, basePrompt)
        if (candidates.isEmpty()) {
            LogBus.warn("$aiProviderId is not fully configured -- check Settings")
            deliverError("El agente no está configurado. Revisa los ajustes.")
            return
        }
        LogBus.log("AI_REQUEST_STARTED sessionId=$sessionId provider=${candidates.first().first.id} fallbacks=${candidates.size - 1} questionLength=${question.length}")
        val turnSessionId = sessionId
        worker.execute {
            val contextPayload = buildContextPayload()
            val fullPrompt = contextPayload + question
            LogBus.log("AI prompt prepared sessionId=$turnSessionId contextLength=${contextPayload.length} questionLength=${question.length}")

            var lastFailure: Exception? = null
            for ((index, entry) in candidates.withIndex()) {
                if (!active || turnSessionId != sessionId) {
                    LogBus.log("AI: aborted fallback loop for abandoned turn $turnSessionId")
                    return@execute
                }
                val (provider, client) = entry
                if (index > 0) {
                    LogBus.warn("AI fallback: switching to ${provider.id} after previous provider failed")
                }

                if (client.supportsToolCalling()) {
                    val executor = AgenticToolExecutor(context, client)
                    try {
                        val result = kotlinx.coroutines.runBlocking {
                            executor.execute(
                                userQuery = fullPrompt,
                                systemPrompt = basePrompt
                            )
                        }
                        if (!result.failed) {
                            LogBus.log("AI_AGENTIC_RESPONSE sessionId=$turnSessionId provider=${provider.id} turns=${result.totalTurns} actions=${result.executedActions.size}")
                            main.post {
                                if (!active || turnSessionId != sessionId) {
                                    LogBus.log("AI: discarded agentic response from abandoned turn $turnSessionId")
                                    return@post
                                }
                                deliverFinal(result.finalAnswer, AiResponse.Source.AI)
                            }
                            return@execute
                        }
                        LogBus.warn("${provider.id} tool-calling returned failure on turn 1; trying fallback/ask")
                        if (index < candidates.size - 1) continue
                    } catch (e: Exception) {
                        LogBus.error("${provider.id} tool-calling request failed", e)
                        lastFailure = e
                        if (index < candidates.size - 1) continue
                    }
                }

                try {
                    val answer = client.ask(fullPrompt)
                    LogBus.log("AI_RESPONSE_RECEIVED sessionId=$turnSessionId provider=${provider.id} answerLength=${answer.length}")
                    // Skills may hit the network: run them here on the worker, never on the main thread.
                    val skillProcessed = runSkills(answer)
                    main.post {
                        if (!active || turnSessionId != sessionId) {
                            LogBus.log("AI: discarded response from abandoned turn $turnSessionId")
                            return@post
                        }
                        deliver(answer, skillProcessed, turnSessionId)
                    }
                    return@execute
                } catch (e: Exception) {
                    LogBus.error("${provider.id} request failed", e)
                    lastFailure = e
                }
            }

            LogBus.error("All AI providers failed (${candidates.size} tried)", lastFailure)
            main.post {
                if (!active || turnSessionId != sessionId) {
                    LogBus.log("AI: discarded error from abandoned turn $turnSessionId")
                    return@post
                }
                deliverError("No pude consultar el agente en este momento.")
            }
        }
    }

    /** Executes `[SKILL: ...]` tags in [rawAnswer]. Blocking: call from [worker] only. */
    private fun runSkills(rawAnswer: String): String {
        if (rawAnswer.isBlank()) return rawAnswer
        return try {
            runBlocking { com.myvu.client.skills.SkillExecutor.processAndExecute(context, rawAnswer) }
        } catch (e: Exception) {
            LogBus.error("AiConversation -> Skill execution failed", e)
            rawAnswer
        }
    }

    /** Main thread: applies legacy actions and hands the answer to [responseDelivery]. */
    private fun deliver(rawAnswer: String?, skillProcessed: String, turnSessionId: String = sessionId) {
        if (!active || turnSessionId != sessionId) return

        if (rawAnswer.isNullOrBlank()) {
            deliverError("No pude obtener respuesta del agente.")
            return
        }

        // 2. Ejecutar validador JSON legacy si aplica
        val parsed = GeminiActionValidator.parse(skillProcessed)
        var heldPrompt: String? = null
        for (action in parsed.actions) {
            val sensitive = SensitiveActionGate.isSensitiveActionType(action.type)
            when (SensitiveActionGate.decide(context, sensitive)) {
                SensitiveActionGate.Decision.ALLOW -> actionExecutor.executeAction(action)
                SensitiveActionGate.Decision.DENY -> {
                    LogBus.warn("AiConversation: Blocked sensitive action '${action.type}' by action policy")
                    heldPrompt = SensitiveActionGate.BLOCKED_MESSAGE
                }
                SensitiveActionGate.Decision.CONFIRM -> {
                    heldPrompt = SensitiveActionGate.hold(
                        SensitiveActionGate.describeAction(action.type, action.arguments)
                    ) {
                        main.post { actionExecutor.executeAction(action) }
                        "Listo."
                    }
                }
            }
        }
        if (heldPrompt != null) {
            deliverFinal(heldPrompt, AiResponse.Source.AI)
            return
        }

        // 3. Procesar acciones legacy por texto/regex
        val processedAnswer = actionExecutor.processAndExecute(skillProcessed)

        val weatherAction = rawAnswer.contains("ACTION:WEATHER_REFRESH", ignoreCase = true) ||
            parsed.actions.any { it.type == "weather_query" }

        if (weatherAction) {
            pendingWeatherResponse = true
            LogBus.log("AI_WEATHER_QUERY_STARTED sessionId=$sessionId")
            actionExecutor.queryWeather { text, success ->
                main.post {
                    if (!active || !pendingWeatherResponse) return@post
                    pendingWeatherResponse = false
                    deliverFinal(
                        text,
                        if (success) AiResponse.Source.WEATHER else AiResponse.Source.ERROR
                    )
                }
            }
            return
        }

        val searchAction = rawAnswer.contains("ACTION:SEARCH=", ignoreCase = true) ||
            parsed.actions.any { it.type == "web_search" }

        if (searchAction) {
            val q = if (rawAnswer.contains("ACTION:SEARCH=", ignoreCase = true)) {
                PhoneActionExecutor.extractValue(rawAnswer, "ACTION:SEARCH=")
            } else {
                parsed.actions.firstOrNull { it.type == "web_search" }?.arguments?.get("query") ?: ""
            }
            if (q.isNotBlank()) {
                pendingExternalSearchResponse = true
                LogBus.log("AI_EXTERNAL_SEARCH_STARTED sessionId=$sessionId query='$q'")
                ExternalInfoService.search(q) { text, success ->
                    main.post {
                        if (!active || !pendingExternalSearchResponse) return@post
                        pendingExternalSearchResponse = false
                        deliverFinal(
                            text,
                            if (success) AiResponse.Source.AI else AiResponse.Source.ERROR
                        )
                    }
                }
                return
            }
        }

        var candidate = if (processedAnswer.isNotBlank()) processedAnswer else parsed.answer
        if (candidate.isBlank()) {
            candidate = rawAnswer
        }

        // 4. Limpieza de respuestas JSON puras para presentación en gafas (HUD) y voz (TTS)
        if (candidate.trim().startsWith("{") && candidate.trim().endsWith("}")) {
            try {
                val json = org.json.JSONObject(candidate.trim())
                candidate = json.optString("answer", json.optString("message", json.optString("response", "")))
            } catch (e: Exception) {
                LogBus.trace("AiConversation: candidate is not JSON envelope: ${e.message}")
            }
        }

        candidate = candidate.replace(Regex("\\[SKILL:\\s*[^\\]]+\\]"), "").trim()

        val finalAnswer = if (candidate.isNotBlank()) {
            candidate
        } else {
            "Acción ejecutada con éxito."
        }

        deliverFinal(finalAnswer, AiResponse.Source.AI)
    }

    private fun deliverFinal(answer: String, source: AiResponse.Source) {
        if (!active) return
        LogBus.log("AI_ACTION_PROCESSED sessionId=$sessionId source=$source answerLength=${answer.length}")
        if (source == AiResponse.Source.AI) {
            memory.addUser(lastQuestion)
            memory.addAssistant(answer)
        }
        UserProfileAnalyzer.getInstance(context).recordMessage(
            sessionId = sessionId,
            direction = "AI",
            content = answer,
            mediaType = "TEXT",
            actionResult = source.name
        )
        responseDelivery.deliver(
            AiResponse(
                sessionId = sessionId,
                text = answer,
                shouldSpeak = true,
                source = source
            )
        )
    }

    private fun cancelPendingTool() {
        pendingWeatherResponse = false
        pendingExternalSearchResponse = false
    }

    private fun deliverError(message: String) {
        cancelPendingTool()
        if (!active) return
        responseDelivery.deliver(
            AiResponse(
                sessionId = sessionId,
                text = message,
                shouldSpeak = true,
                source = AiResponse.Source.ERROR
            )
        )
    }

    fun askText(question: String?) {
        if (question.isNullOrBlank()) return
        main.post {
            if (active) abandon()
            active = true
            stopRequested = false
            textMode = true
            turnCount = 0
            send(AiProtocol.assistantConfig(Prefs.voiceWakeupEnabled(context), com.myvu.client.service.BluetoothDeviceManager.getInstance(context).isActiveListeningEnabledBlocking()))
            prepareTts()
            sessionId = UUID.randomUUID().toString()

            send(AiProtocol.sessionAck(sessionId))
            send(AiProtocol.asrResult(sessionId, question.trim(), true))
            send(AiProtocol.vrState(AiProtocol.VR_PROCESSION))
            send(AiProtocol.chatQuery(sessionId, question.trim()))
            LogBus.log("AI (typed): ${question.trim()}")
            askAi(question.trim())
        }
    }

    private fun nextTurn() {
        if (!active) return
        if (stopRequested) {
            LogBus.log("AI: page was closed -- ending the conversation")
            finish()
            return
        }
        if (++turnCount >= MAX_TURNS) {
            LogBus.log("AI: conversation limit reached")
            finish()
            return
        }

        startListening("follow-up ${turnCount + 1}")
    }

    private fun finish() {
        if (!active) return
        active = false
        try {
            cancelPendingTool()
            responseDelivery.cancel()
            stopRequested = false
            if (usesAndroidSpeech) {
                androidSpeech.cancel()
                nativeSpeechSessionId = null
            }
        } catch (e: Exception) {
            LogBus.warn("Error during session cancel: ${e.message}")
        } finally {
            mic.stop()
            decoding = false
            try { decoder.stop() } catch (e: Exception) { LogBus.trace("decoder.stop: ${e.message}") }
            main.removeCallbacks(silenceTimeout)
            main.removeCallbacks(utteranceCap)
            main.removeCallbacks(silenceWatchdog)
            send(AiProtocol.vrState(AiProtocol.VR_CLOSE))
            LogBus.trace("AI conversation ended")
        }
    }

    private fun abandon() {
        active = false
        cancelPendingTool()
        try { tts.stop() } catch (e: Exception) { LogBus.trace("tts.stop: ${e.message}") }
        stopRequested = false
        mic.stop()
        decoding = false
        try { decoder.stop() } catch (e: Exception) { LogBus.trace("decoder.stop: ${e.message}") }
        main.removeCallbacks(silenceTimeout)
        main.removeCallbacks(utteranceCap)
        main.removeCallbacks(silenceWatchdog)
    }

    fun stop() {
        main.post { finish() }
    }

    fun shutdown() {
        stop()
        main.post { tts.shutdown() }
        worker.shutdownNow()
        audio.shutdownNow()
    }

    private fun prepareTts() {
        tts.init()
    }

    private fun send(actionJson: String?) {
        if (actionJson == null) return
        sender.send(actionJson, AiProtocol.PKG, AiProtocol.PKG)
    }

    companion object {
        private const val SILENCE_HOLD_MS = 1200L
        private const val SPEECH_ENERGY = 75.0
        private const val MAX_SPEECH_THRESHOLD = 200.0
        private const val SPEECH_OVER_NOISE = 2.5
        private const val NOISE_CALIBRATION_CHUNKS = 12
        private const val CALIBRATION_LOUD_STREAK = 3
        private const val NO_SPEECH_TIMEOUT_MS = 5500L
        private const val MAX_UTTERANCE_MS = 20000L
        private const val CAPTION_WORD_MS = 70L
        private const val DUPLICATE_TRIGGER_MS = 1500L
        private const val MAX_TURNS = 2
        private const val SPOKEN_FOLLOW_UP_TURNS = false

        @Volatile
        @JvmStatic
        var isConversationActive: Boolean = false
            internal set

        private val STOP_PHRASES = arrayOf(
            "stop", "goodbye", "good bye", "bye", "exit", "quit",
            "that's all", "thats all", "that is all", "never mind", "nevermind",
            "thank you", "thanks", "cancel", "end"
        )

        private fun isStopPhrase(text: String): Boolean {
            val t = text.trim().lowercase(Locale.US).replace(Regex("[.!?,]"), "")
            for (phrase in STOP_PHRASES) {
                if (t == phrase) return true
            }
            return false
        }
    }
}
