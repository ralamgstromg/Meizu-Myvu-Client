package com.myvu.client.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent
import com.myvu.client.app.feature.GestureAction
import com.myvu.client.app.feature.Notifications
import com.myvu.client.app.feature.SystemSettings
import com.myvu.client.app.feature.Teleprompter
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.audio.GeminiAudioRouter
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.database.AppDatabase
import com.myvu.client.media.MediaPlaybackHelper
import com.myvu.client.media.PlaybackAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles button gestures (1 Tap, 2 Taps, 3 Taps, Long Press) from connected Bluetooth
 * Headphones, Earbuds, and Generic Bluetooth Peripherals.
 */
class HeadphoneGestureManager private constructor(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val db = AppDatabase.getInstance(context)
    private val dao = db.bluetoothDeviceDao()

    /** Spoken output the headset button can interrupt. Replaceable in tests. */
    interface SpeechOutput {
        fun isSpeaking(): Boolean
        fun stop()
    }

    internal var speech: SpeechOutput = object : SpeechOutput {
        override fun isSpeaking() = TextToSpeechHelper.isSpeaking()
        override fun stop() = TextToSpeechHelper.stop()
    }

    @Volatile
    private var lastKnownActiveDevice: BluetoothDeviceEntity? = null

    private var lastTapTime = 0L
    private var tapCount = 0
    private var bargeInStoppedAtMs = 0L
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val tapEvaluatorRunnable = Runnable {
        val count = tapCount
        tapCount = 0
        lastTapTime = 0L
        bargeInStoppedAtMs = 0L
        scope.launch {
            dispatchTapGesture(count)
        }
    }

    private fun resolveTapCommitDelayMs(): Long {
        val dev = BluetoothDeviceManager.getInstance(context).getActiveNonGlassesDevice()
            ?: lastKnownActiveDevice
            ?: return TAP_TRIPLE_COMMIT_DELAY_MS
        val hasTap3 = CommonDeviceActions.normalize(dev.tap3Action) != "NONE"
        val hasTap2 = CommonDeviceActions.normalize(dev.tap2Action) != "NONE"
        return when {
            hasTap3 -> TAP_TRIPLE_COMMIT_DELAY_MS
            hasTap2 -> TAP_DOUBLE_COMMIT_DELAY_MS
            else -> 0L
        }
    }

    /**
     * Called when a media button (e.g. KEYCODE_HEADSETHOOK, PLAY_PAUSE, PLAY, PAUSE, NEXT, PREVIOUS)
     * is pressed on Bluetooth headphones/peripherals.
     */
    fun onHeadsetButtonEvent(keyCode: Int, action: Int): Boolean {
        if (action != KeyEvent.ACTION_DOWN) return false

        when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                val now = SystemClock.uptimeMillis()
                // Barge-in: first tap silences active TTS; subsequent taps within TAP_WINDOW_MS
                // still combine into double/triple tap gestures so 3-tap Gemini Live is not lost.
                if (tapCount == 0 && speech.isSpeaking()) {
                    speech.stop()
                    bargeInStoppedAtMs = now
                    LogBus.log("HeadphoneGestureManager -> Tap during speech (keyCode=$keyCode): TTS stopped (barge-in)")
                    return true
                }
                handler.removeCallbacks(tapEvaluatorRunnable)

                if (tapCount == 0 && bargeInStoppedAtMs > 0L && (now - bargeInStoppedAtMs) <= TAP_WINDOW_MS) {
                    tapCount = 2
                    bargeInStoppedAtMs = 0L
                } else if (lastTapTime > 0L && (now - lastTapTime) <= TAP_WINDOW_MS) {
                    tapCount++
                } else {
                    tapCount = 1
                    bargeInStoppedAtMs = 0L
                }
                lastTapTime = now
                val commitDelay = resolveTapCommitDelayMs()
                LogBus.log("HeadphoneGestureManager -> keyCode=$keyCode tapCount=$tapCount commitDelay=${commitDelay}ms")

                when {
                    tapCount >= 3 -> {
                        val count = tapCount
                        tapCount = 0
                        lastTapTime = 0L
                        bargeInStoppedAtMs = 0L
                        scope.launch { dispatchTapGesture(count) }
                    }
                    tapCount == 1 && commitDelay == 0L -> {
                        tapCount = 0
                        lastTapTime = 0L
                        bargeInStoppedAtMs = 0L
                        scope.launch { dispatchTapGesture(1) }
                    }
                    else -> {
                        handler.postDelayed(tapEvaluatorRunnable, commitDelay)
                    }
                }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> {
                // Most TWS earbuds map physical 2-tap directly to AVRCP KEYCODE_MEDIA_NEXT.
                scope.launch { dispatchTapGesture(2, "Doble toque (AVRCP Next)") }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> {
                // Most TWS earbuds map physical 3-tap directly to AVRCP KEYCODE_MEDIA_PREVIOUS.
                scope.launch { dispatchTapGesture(3, "Triple toque (AVRCP Previous)") }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                scope.launch { executeAction("MEDIA_NEXT", "Avance rápido") }
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                scope.launch { executeAction("MEDIA_PREV", "Retroceso") }
                return true
            }
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST -> {
                if (GeminiAudioRouter.isLiveSessionActive()) {
                    GeminiAudioRouter.stopSession(context, "headset_voice_assist_toggle")
                    LogBus.log("HeadphoneGestureManager -> KEYCODE_VOICE_ASSIST toggled active Gemini Live off")
                    return true
                }
                scope.launch { dispatchLongPressGesture() }
                return true
            }
        }
        return false
    }

    internal suspend fun getActiveHeadphone(): BluetoothDeviceEntity? {
        val all = dao.getAllDevices().filter { it.deviceType != BluetoothDeviceType.SMART_GLASSES.name }
        val realDevices = all.filterNot {
            it.macAddress.equals(BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC, ignoreCase = true)
        }
        val candidates = realDevices.ifEmpty { all }
        val connected = candidates.filter { it.isConnected }
        return (connected.firstOrNull { it.isPrimary }
            ?: connected.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
            ?: connected.firstOrNull()
            ?: candidates.firstOrNull { it.isPrimary }
            ?: candidates.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
            ?: candidates.firstOrNull()).also {
            if (it != null) lastKnownActiveDevice = it
        }
    }

    internal suspend fun dispatchTapGesture(count: Int, sourceLabel: String = "Gesto $count toque(s)") {
        val activeDevice = getActiveHeadphone()

        val rawAction = when (count) {
            1 -> activeDevice?.tap1Action ?: "MEDIA_PLAY_PAUSE"
            2 -> activeDevice?.tap2Action ?: "LAUNCH_GEMINI"
            3 -> activeDevice?.tap3Action ?: "LAUNCH_PHONE_ASSISTANT"
            else -> activeDevice?.tap3Action ?: "LAUNCH_PHONE_ASSISTANT"
        }
        val actionName = CommonDeviceActions.normalize(rawAction.ifBlank { "NONE" })

        LogBus.log("HeadphoneGestureManager [${activeDevice?.name ?: "default"}] -> $sourceLabel -> Executing: $actionName")
        executeAction(actionName, sourceLabel)
    }

    internal suspend fun dispatchLongPressGesture() {
        val activeDevice = getActiveHeadphone()
        val rawAction = activeDevice?.longPressAction ?: "CREATE_AI_NOTE"
        val actionName = CommonDeviceActions.normalize(rawAction.ifBlank { "NONE" })
        LogBus.log("HeadphoneGestureManager [${activeDevice?.name ?: "default"}] -> Detected Long Press -> Executing: $actionName")
        executeAction(actionName, "Pulsación larga")
    }

    suspend fun executeAction(actionName: String, sourceDesc: String) {
        val activeDevice = getActiveHeadphone()
        val ttsEnabled = activeDevice?.ttsEnabled ?: true

        if (GestureAction.isAppAction(actionName)) {
            val pkg = GestureAction.getAppPackage(actionName)
            if (!pkg.isNullOrBlank()) {
                TouchGestureManager.launchApp(context, pkg)
                return
            }
        }

        val normalizedAction = CommonDeviceActions.normalize(actionName)
        when (GestureAction.fromId(normalizedAction)) {
            GestureAction.VOICE_AGENT_AURA,
            GestureAction.LAUNCH_LOCAL_AI -> {
                if (ttsEnabled) TextToSpeechHelper.speak("Te escucho", context = context)
                TouchGestureManager.launchAuraVoiceChat(context)
            }
            GestureAction.HUD_DASHBOARD -> {
                // Only applicable when glasses are active
            }
            GestureAction.LAUNCH_GEMINI -> {
                // Short earcon cue avoids TTS audio leaking into Gemini's microphone or stealing SCO focus.
                if (ttsEnabled) playShortAudioCue()
                TouchGestureManager.launchGeminiAssistant(context, isLive = false)
            }
            GestureAction.LAUNCH_GEMINI_LIVE -> {
                if (GeminiAudioRouter.isLiveSessionActive()) {
                    GeminiAudioRouter.stopSession(context, "headphone_action_toggle")
                    if (ttsEnabled) TextToSpeechHelper.speak("Gemini Live finalizado", context = context)
                } else {
                    if (ttsEnabled) playShortAudioCue()
                    TouchGestureManager.launchGeminiAssistant(context, isLive = true)
                }
            }
            GestureAction.LAUNCH_PHONE_ASSISTANT -> {
                if (ttsEnabled) playShortAudioCue()
                TouchGestureManager.launchPhoneAssistant(context)
            }
            GestureAction.CREATE_AI_NOTE -> {
                if (ttsEnabled) TextToSpeechHelper.speak("Crear nota con IA", context = context)
                TouchGestureManager.launchAiNoteRecorder(context)
            }
            GestureAction.READ_UNREAD_NOTIFICATIONS -> {
                val summary = MirrorNotificationListener.getUnreadSummary(null)
                if (summary.isBlank() || summary.contains("No tienes notificaciones")) {
                    if (ttsEnabled) TextToSpeechHelper.speak("No tienes notificaciones pendientes.", context = context)
                } else {
                    if (ttsEnabled) TextToSpeechHelper.speak(summary, context = context)
                }
            }
            GestureAction.DAILY_BRIEFING -> {
                if (ttsEnabled) TextToSpeechHelper.speak("Generando tu resumen del día...", context = context)
                val briefing = com.myvu.client.ai.DailyBriefingService.generateBriefingText(context)
                if (ttsEnabled) TextToSpeechHelper.speak(briefing, context = context)
            }
            GestureAction.WEATHER_SYNC -> {
                val conn = MyvuService.activeConnection()
                if (conn != null) {
                    conn.syncWeatherNow()
                    conn.sendAction(Notifications.buildShow("MYVU", "Actualizando clima..."))
                } else if (ttsEnabled) {
                    val lastWeather = com.myvu.client.weather.WeatherSync.lastSummary
                    val msg = if (!lastWeather.isNullOrBlank()) "Clima actual: $lastWeather" else "Clima sincronizado."
                    TextToSpeechHelper.speak(msg, context = context)
                }
            }
            GestureAction.TOGGLE_MIRROR -> {
                val enabled = !Prefs.mirrorEnabled(context)
                Prefs.setMirrorEnabled(context, enabled)
                val label = "Espejo notificaciones: " + if (enabled) "Activado" else "Desactivado"
                MyvuService.activeConnection()?.sendAction(Notifications.buildShow("MYVU", label))
                if (ttsEnabled) TextToSpeechHelper.speak(label, context = context)
            }
            GestureAction.OPEN_TELEPROMPTER -> {
                val conn = MyvuService.activeConnection()
                if (conn != null) {
                    conn.sendAction(Teleprompter.buildOpen("", "MYVU"))
                } else if (ttsEnabled) {
                    TextToSpeechHelper.speak("Teleprompter disponible al conectar las gafas.", context = context)
                }
            }
            GestureAction.ZEN_MODE -> {
                val enabled = !Prefs.zenModeEnabled(context)
                Prefs.setZenModeEnabled(context, enabled)
                val label = "Modo Zen: " + if (enabled) "Activado" else "Desactivado"
                MyvuService.activeConnection()?.let { conn ->
                    conn.sendAction(SystemSettings.setZenMode(enabled))
                    conn.sendAction(Notifications.buildShow("MYVU", label))
                }
                if (ttsEnabled) TextToSpeechHelper.speak(label, context = context)
            }
            GestureAction.MEDIA_PLAY_PAUSE -> {
                val controller = MediaPlaybackHelper.getActiveController(context)
                if (controller != null) {
                    val isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING
                    MediaPlaybackHelper.executePlaybackAction(
                        context,
                        if (isPlaying) PlaybackAction.PAUSE else PlaybackAction.PLAY
                    )
                } else {
                    MediaPlaybackHelper.sendMediaKeyEvent(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            }
            GestureAction.MEDIA_NEXT -> {
                MediaPlaybackHelper.executePlaybackAction(context, PlaybackAction.NEXT)
            }
            GestureAction.MEDIA_PREV -> {
                MediaPlaybackHelper.executePlaybackAction(context, PlaybackAction.PREVIOUS)
            }
            GestureAction.LAUNCH_APP -> {
                val pkg = GestureAction.getAppPackage(actionName)
                if (!pkg.isNullOrBlank()) {
                    TouchGestureManager.launchApp(context, pkg)
                }
            }
            GestureAction.NONE -> {
                LogBus.log("HeadphoneGestureManager -> Action NONE ($sourceDesc)")
            }
        }
    }

    private fun playShortAudioCue() {
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 55)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 80)
            handler.postDelayed({ runCatching { tg.release() } }, 150L)
        }
    }

    companion object {
        private const val TAP_WINDOW_MS = 650L
        internal const val TAP_DOUBLE_COMMIT_DELAY_MS = 350L
        internal const val TAP_TRIPLE_COMMIT_DELAY_MS = 520L
        internal const val TAP_COMMIT_DELAY_MS = TAP_TRIPLE_COMMIT_DELAY_MS

        @Volatile
        private var INSTANCE: HeadphoneGestureManager? = null

        fun getInstance(context: Context): HeadphoneGestureManager {
            val appCtx = context.applicationContext
            val current = INSTANCE
            if (current != null && current.context === appCtx) return current
            return synchronized(this) {
                val checked = INSTANCE
                if (checked != null && checked.context === appCtx) checked
                else HeadphoneGestureManager(appCtx).also { INSTANCE = it }
            }
        }
    }
}
