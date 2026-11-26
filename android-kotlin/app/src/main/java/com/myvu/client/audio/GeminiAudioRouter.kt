package com.myvu.client.audio

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.service.AutoSendAccessibilityService
import java.util.concurrent.atomic.AtomicInteger

enum class GeminiAudioSessionMode {
    IDLE,
    VOICE_TURN,
    LIVE_CONTINUOUS
}

/**
 * Centralizes Bluetooth SCO / LE Audio communication routing for Gemini Voice and Gemini Live.
 *
 * Keeps Bluetooth microphone routing alive when the phone enters pocket/screen-off during
 * multi-turn Gemini Live sessions, while releasing single-turn voice sessions back to A2DP
 * once recording completes or the capture window expires.
 */
object GeminiAudioRouter {

    private const val READY_TIMEOUT_MS = 450L
    private const val LEGACY_SCO_READY_TIMEOUT_MS = 500L
    private const val VOICE_INITIAL_WINDOW_MS = 12_000L
    private const val VOICE_POST_MIC_WINDOW_MS = 9_000L
    private const val VOICE_POST_RECORD_RELEASE_DELAY_MS = 1_200L
    private const val TYPE_BLE_HEADSET_COMPAT = 26
    private const val TYPE_HEARING_AID_COMPAT = 23

    data class BtCommDeviceCandidate(
        val index: Int,
        val type: Int,
        val macAddress: String?,
        val productName: String?
    )

    private val handler = Handler(Looper.getMainLooper())
    private val sessionSeq = AtomicInteger(0)

    @Volatile
    private var currentMode: GeminiAudioSessionMode = GeminiAudioSessionMode.IDLE

    @Volatile
    private var captureWindowExpiresAtMs: Long = 0L

    @Volatile
    private var timeProvider: () -> Long = { System.currentTimeMillis() }

    private var releaseRunnable: Runnable? = null
    private var readyFallbackRunnable: Runnable? = null
    private var commChangedListener: Any? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private var scoStateReceiver: BroadcastReceiver? = null
    private var registeredAppContext: Context? = null
    private var wasRecordingActive: Boolean = false

    @JvmStatic
    fun currentMode(): GeminiAudioSessionMode = currentMode

    @JvmStatic
    fun isSessionActive(): Boolean = currentMode != GeminiAudioSessionMode.IDLE

    @JvmStatic
    fun isLiveSessionActive(): Boolean = currentMode == GeminiAudioSessionMode.LIVE_CONTINUOUS

    @JvmStatic
    fun shouldPreserveAudioOnScreenOff(context: Context): Boolean {
        val now = timeProvider()
        return when (currentMode) {
            GeminiAudioSessionMode.LIVE_CONTINUOUS -> Prefs.isGeminiKeepLiveAudioOnScreenOff(context)
            GeminiAudioSessionMode.VOICE_TURN -> now < captureWindowExpiresAtMs
            GeminiAudioSessionMode.IDLE -> false
        }
    }

    @JvmStatic
    fun selectPreferredBluetoothCandidate(
        candidates: List<BtCommDeviceCandidate>,
        preferredMac: String? = null,
        preferredName: String? = null
    ): Int? {
        val supported = candidates.filter { isSupportedBluetoothCommType(it.type) }
        if (supported.isEmpty()) return null

        val cleanMac = preferredMac?.trim().orEmpty()
        if (cleanMac.isNotEmpty()) {
            supported.firstOrNull {
                !it.macAddress.isNullOrBlank() && it.macAddress.equals(cleanMac, ignoreCase = true)
            }?.let { return it.index }
        }

        val cleanName = preferredName?.trim().orEmpty()
        if (cleanName.isNotEmpty()) {
            supported.firstOrNull { candidate ->
                val pname = candidate.productName?.trim().orEmpty()
                pname.isNotEmpty() && (pname.equals(cleanName, ignoreCase = true) ||
                    pname.contains(cleanName, ignoreCase = true) ||
                    cleanName.contains(pname, ignoreCase = true))
            }?.let { return it.index }
        }

        // Prefer active SCO / LE Headset over Hearing Aid
        return (supported.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == TYPE_BLE_HEADSET_COMPAT
        } ?: supported.first()).index
    }

    @RequiresApi(Build.VERSION_CODES.S)
    fun findPreferredBluetoothCommDevice(
        devices: List<AudioDeviceInfo>,
        preferredMac: String? = null,
        preferredName: String? = null
    ): AudioDeviceInfo? {
        val candidates = devices.mapIndexed { idx, info ->
            val addr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address else null
            BtCommDeviceCandidate(
                index = idx,
                type = info.type,
                macAddress = addr,
                productName = info.productName?.toString()
            )
        }
        val selectedIndex = selectPreferredBluetoothCandidate(candidates, preferredMac, preferredName)
        return selectedIndex?.let { devices.getOrNull(it) }
    }

    @JvmStatic
    @JvmOverloads
    fun startSession(
        context: Context,
        mode: GeminiAudioSessionMode,
        preferredDevice: BluetoothDeviceEntity? = null,
        onAudioReady: () -> Unit = {}
    ) {
        if (mode == GeminiAudioSessionMode.IDLE) {
            stopSession(context, "start_idle")
            onAudioReady()
            return
        }

        val appContext = context.applicationContext
        val mySeq = sessionSeq.incrementAndGet()
        clearCallbacksOnly()
        registeredAppContext = appContext

        currentMode = mode
        wasRecordingActive = false
        val initialWindow = if (mode == GeminiAudioSessionMode.LIVE_CONTINUOUS) {
            Prefs.geminiLiveScoTimeoutMinutes(appContext) * 60_000L
        } else {
            VOICE_INITIAL_WINDOW_MS
        }
        captureWindowExpiresAtMs = timeProvider() + initialWindow

        val safetyRelease = Runnable {
            if (sessionSeq.get() == mySeq) {
                LogBus.log("GeminiAudioRouter -> Safety timeout reached ($mode); releasing Bluetooth audio")
                stopSession(appContext, "safety_timeout")
            }
        }
        releaseRunnable = safetyRelease
        handler.postDelayed(safetyRelease, initialWindow)

        val forceSco = Prefs.isGeminiForceScoEnabled(appContext)
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (!forceSco || am == null) {
            LogBus.log("GeminiAudioRouter -> Native audio routing kept (forceSco=$forceSco, mode=$mode)")
            onAudioReady()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            LogBus.warn("GeminiAudioRouter -> Missing BLUETOOTH_CONNECT; skipping forced communication device")
            onAudioReady()
            return
        }

        if (mode == GeminiAudioSessionMode.VOICE_TURN) {
            registerRecordingObserver(appContext, am, mySeq)
        }

        var readyDispatched = false
        fun dispatchReadyOnce(source: String) {
            if (readyDispatched || sessionSeq.get() != mySeq) return
            readyDispatched = true
            readyFallbackRunnable?.let { handler.removeCallbacks(it) }
            readyFallbackRunnable = null
            LogBus.log("GeminiAudioRouter -> Bluetooth audio ready ($source, mode=$mode)")
            onAudioReady()
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val selected = findPreferredBluetoothCommDevice(
                    am.availableCommunicationDevices,
                    preferredMac = preferredDevice?.macAddress,
                    preferredName = preferredDevice?.name
                )
                if (selected == null) {
                    LogBus.log("GeminiAudioRouter -> No BT SCO/BLE communication device available; launching with default routing")
                    dispatchReadyOnce("no_bt_comm_device")
                    return
                }

                if (am.communicationDevice?.id == selected.id && am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    LogBus.log("GeminiAudioRouter -> Reusing active BT communication device (${selected.productName})")
                    dispatchReadyOnce("already_active")
                    return
                }

                val listener = AudioManager.OnCommunicationDeviceChangedListener { activeDevice ->
                    if (sessionSeq.get() != mySeq) return@OnCommunicationDeviceChangedListener
                    if (activeDevice != null && isSupportedBluetoothCommType(activeDevice.type)) {
                        unregisterCommListener(am)
                        dispatchReadyOnce("comm_listener:${activeDevice.productName}")
                    }
                }
                commChangedListener = listener
                am.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)

                am.mode = AudioManager.MODE_IN_COMMUNICATION
                val accepted = am.setCommunicationDevice(selected)
                LogBus.log("GeminiAudioRouter -> Requested BT comm device ${selected.productName} (type=${selected.type}, accepted=$accepted, mode=$mode)")

                if (!accepted) {
                    unregisterCommListener(am)
                    dispatchReadyOnce("set_comm_rejected")
                    return
                }

                val fallback = Runnable {
                    unregisterCommListener(am)
                    dispatchReadyOnce("comm_timeout_${READY_TIMEOUT_MS}ms")
                }
                readyFallbackRunnable = fallback
                handler.postDelayed(fallback, READY_TIMEOUT_MS)
            } else {
                startLegacyScoWithWait(appContext, am, mySeq) { src -> dispatchReadyOnce(src) }
            }
        } catch (e: SecurityException) {
            LogBus.warn("GeminiAudioRouter -> SecurityException routing BT audio: ${e.message}")
            dispatchReadyOnce("security_exception")
        } catch (e: Exception) {
            LogBus.warn("GeminiAudioRouter -> Failed routing BT audio: ${e.message}")
            dispatchReadyOnce("error")
        }
    }

    @JvmStatic
    fun notifyVoiceMicActivated(context: Context) {
        if (currentMode != GeminiAudioSessionMode.VOICE_TURN) return
        val appContext = context.applicationContext
        val mySeq = sessionSeq.get()
        captureWindowExpiresAtMs = timeProvider() + VOICE_POST_MIC_WINDOW_MS
        releaseRunnable?.let { handler.removeCallbacks(it) }
        val updatedRelease = Runnable {
            if (sessionSeq.get() == mySeq && currentMode == GeminiAudioSessionMode.VOICE_TURN) {
                LogBus.log("GeminiAudioRouter -> Voice turn window ended; restoring A2DP for Gemini reply")
                stopSession(appContext, "voice_turn_window_elapsed")
            }
        }
        releaseRunnable = updatedRelease
        handler.postDelayed(updatedRelease, VOICE_POST_MIC_WINDOW_MS)
        LogBus.log("GeminiAudioRouter -> Mic activated; extending voice capture window (${VOICE_POST_MIC_WINDOW_MS}ms)")
    }

    @JvmStatic
    @JvmOverloads
    fun stopSession(context: Context, reason: String = "manual") {
        val prevMode = currentMode
        sessionSeq.incrementAndGet()
        currentMode = GeminiAudioSessionMode.IDLE
        captureWindowExpiresAtMs = 0L
        wasRecordingActive = false
        AutoSendAccessibilityService.resetGeminiUiObservation()
        clearCallbacksOnly()

        val appContext = context.applicationContext
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
                if (am.mode != AudioManager.MODE_NORMAL) {
                    am.mode = AudioManager.MODE_NORMAL
                }
            } else {
                @Suppress("DEPRECATION")
                if (am.isBluetoothScoOn) {
                    am.stopBluetoothSco()
                    am.isBluetoothScoOn = false
                }
                if (am.mode != AudioManager.MODE_NORMAL) {
                    am.mode = AudioManager.MODE_NORMAL
                }
            }
            if (prevMode != GeminiAudioSessionMode.IDLE) {
                LogBus.log("GeminiAudioRouter -> Released Bluetooth audio (prev=$prevMode, reason=$reason)")
            }
        } catch (e: Exception) {
            LogBus.warn("GeminiAudioRouter -> Error stopping BT audio ($reason): ${e.message}")
        }
    }

    internal fun resetForTesting(customTimeProvider: (() -> Long)? = null) {
        sessionSeq.incrementAndGet()
        currentMode = GeminiAudioSessionMode.IDLE
        captureWindowExpiresAtMs = 0L
        wasRecordingActive = false
        AutoSendAccessibilityService.resetGeminiUiObservation()
        clearCallbacksOnly()
        timeProvider = customTimeProvider ?: { System.currentTimeMillis() }
    }

    internal fun isSupportedBluetoothCommType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == TYPE_BLE_HEADSET_COMPAT ||
            type == TYPE_HEARING_AID_COMPAT
    }

    @Suppress("DEPRECATION")
    private fun startLegacyScoWithWait(
        appContext: Context,
        am: AudioManager,
        mySeq: Int,
        onReady: (String) -> Unit
    ) {
        if (am.isBluetoothScoOn) {
            onReady("legacy_sco_already_on")
            return
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) return
                val state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR)
                if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED && sessionSeq.get() == mySeq) {
                    unregisterLegacyReceiver()
                    onReady("legacy_sco_connected")
                }
            }
        }
        scoStateReceiver = receiver
        val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }

        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.startBluetoothSco()
        am.isBluetoothScoOn = true

        val fallback = Runnable {
            unregisterLegacyReceiver()
            onReady("legacy_sco_timeout_${LEGACY_SCO_READY_TIMEOUT_MS}ms")
        }
        readyFallbackRunnable = fallback
        handler.postDelayed(fallback, LEGACY_SCO_READY_TIMEOUT_MS)
    }

    private fun registerRecordingObserver(appContext: Context, am: AudioManager, mySeq: Int) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                if (sessionSeq.get() != mySeq || currentMode != GeminiAudioSessionMode.VOICE_TURN) return
                val active = !configs.isNullOrEmpty()
                if (active) {
                    wasRecordingActive = true
                    captureWindowExpiresAtMs = maxOf(captureWindowExpiresAtMs, timeProvider() + VOICE_POST_MIC_WINDOW_MS)
                } else if (wasRecordingActive) {
                    wasRecordingActive = false
                    releaseRunnable?.let { handler.removeCallbacks(it) }
                    val quickRelease = Runnable {
                        if (sessionSeq.get() == mySeq && currentMode == GeminiAudioSessionMode.VOICE_TURN) {
                            LogBus.log("GeminiAudioRouter -> Recording stopped; releasing SCO to A2DP for Gemini answer")
                            stopSession(appContext, "recording_finished")
                        }
                    }
                    releaseRunnable = quickRelease
                    handler.postDelayed(quickRelease, VOICE_POST_RECORD_RELEASE_DELAY_MS)
                }
            }
        }
        recordingCallback = callback
        runCatching { am.registerAudioRecordingCallback(callback, handler) }
    }

    private fun clearCallbacksOnly() {
        releaseRunnable?.let { handler.removeCallbacks(it) }
        releaseRunnable = null
        readyFallbackRunnable?.let { handler.removeCallbacks(it) }
        readyFallbackRunnable = null
        unregisterLegacyReceiver()
        registeredAppContext?.let { ctx ->
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                unregisterCommListener(am)
                recordingCallback?.let { cb -> runCatching { am.unregisterAudioRecordingCallback(cb) } }
            }
        }
        recordingCallback = null
    }

    private fun unregisterCommListener(am: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (commChangedListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let { listener ->
                runCatching { am.removeOnCommunicationDeviceChangedListener(listener) }
            }
        }
        commChangedListener = null
    }

    private fun unregisterLegacyReceiver() {
        val ctx = registeredAppContext
        val rx = scoStateReceiver
        if (ctx != null && rx != null) {
            runCatching { ctx.unregisterReceiver(rx) }
        }
        scoStateReceiver = null
    }
}
