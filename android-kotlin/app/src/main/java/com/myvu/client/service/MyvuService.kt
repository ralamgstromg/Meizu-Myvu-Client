package com.myvu.client.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.myvu.client.app.feature.GlassGesture
import com.myvu.client.audio.GeminiAudioRouter
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.core.errors.AppError
import com.myvu.client.health.HealthService
import com.myvu.client.hud.ContextualHudWorker
import com.myvu.client.ui.ConnectActivity
import java.lang.ref.WeakReference

/**
 * Holds the glasses connection for as long as the user wants it up, and hosts the
 * MediaSession bridge for Bluetooth headphones/earbuds/peripherals when glasses are idle or
 * when a non-glasses device is marked as Primary.
 */
class MyvuService : Service(), ConnectionManager.Listener {

    private var connection: ConnectionManager? = null
    private var mediaSession: MediaSession? = null
    private var mediaPriorityClaimedForSession = false
    private var screenOffReceiverRegistered = false
    private var lastState: ConnectionState = ConnectionState.IDLE
    private var lastError: AppError? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastHookTime = 0L
    private var hookTapCount = 0
    private val hookRunnable = Runnable {
        val count = hookTapCount
        hookTapCount = 0
        lastHookTime = 0L
        val gesture = when {
            count >= 3 -> GlassGesture.TRIPLE_TAP
            count == 2 -> GlassGesture.DOUBLE_TAP
            else -> GlassGesture.TAP
        }
        LogBus.log("Bluetooth media button -> $gesture (tap count=$count)")
        connection?.executeGesture(gesture, gesture.code)
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                if (GeminiAudioRouter.shouldPreserveAudioOnScreenOff(this@MyvuService)) {
                    LogBus.log("MyvuService -> Screen off: preserving active Gemini Bluetooth audio session (mode=${GeminiAudioRouter.currentMode()})")
                } else {
                    LogBus.log("MyvuService -> Screen off detected: releasing Bluetooth SCO audio and stopping scans")
                    com.myvu.client.app.feature.TouchGestureManager.releaseBluetoothSco(this@MyvuService)
                }
                try {
                    BluetoothDeviceManager.getInstance(this@MyvuService).stopScanning()
                } catch (e: Exception) {
                    LogBus.warn("MyvuService -> stopScanning on screen off failed: ${e.message}")
                }
            }
        }
    }

    inner class LocalBinder : Binder() {
        fun getService(): MyvuService = this@MyvuService
    }

    private val binder: IBinder = LocalBinder()

    override fun onCreate() {
        super.onCreate()
        serviceInstance = WeakReference(this)
        Prefs.loggingEnabled(this)
        createNotificationChannel()
        connection = ConnectionManager(this, this)
        active = connection
        setupMediaSession()
        // No inicializar TTS en frío: se enlaza de forma perezosa cuando realmente se hable.
        val bdm = BluetoothDeviceManager.getInstance(this)
        bdm.syncPairedDevices()
        applyIdleResourceState(bdm.hasAnyConnectedDevice())
        AutoSendAccessibilityService.checkAndRestoreOrNotify(this)
        try {
            registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
            screenOffReceiverRegistered = true
        } catch (e: Exception) {
            LogBus.warn("MyvuService -> Failed to register screenOffReceiver: ${e.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        if (ACTION_STOP == action) {
            LogBus.log("MyvuService -> Received ACTION_STOP: performing total disconnection and full service inactivation")
            // Satisfy startForegroundService() contract on API 26+ before stopping so Android never throws ForegroundServiceDidNotStartInTimeException.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startInForeground("Desconectando...")
            }
            Prefs.setAutoReconnectEnabled(this, false)
            ServiceWatchdogReceiver.cancelWatchdog(this)
            ContextualHudWorker.cancel(this)
            com.myvu.client.app.feature.TouchGestureManager.releaseBluetoothSco(this)
            TextToSpeechHelper.shutdown()
            try {
                BluetoothDeviceManager.getInstance(this).stopScanning()
                BluetoothDeviceManager.getInstance(this).markAllDevicesDisconnectedAsync()
            } catch (e: Exception) {
                LogBus.warn("MyvuService -> Cleanup BT devices failed on stop: ${e.message}")
            }
            try {
                HealthService.syncWithConnectedDevices(this, hasConnectedDevice = false)
            } catch (e: Exception) {
                LogBus.warn("MyvuService -> Failed to unregister health sensor: ${e.message}")
            }
            try {
                mediaSession?.isActive = false
                mediaSession?.release()
            } catch (ignored: Throwable) {
                LogBus.trace("MyvuService -> MediaSession release on stop: ${ignored.message}")
            }
            mediaPriorityClaimedForSession = false
            mediaSession = null
            connection?.stop()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val initialStatus = if (ACTION_START_HEADPHONE_SESSION == action) {
            "Dispositivo Bluetooth activo"
        } else {
            "Conectando..."
        }
        if (!startInForeground(initialStatus)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (ACTION_START_HEADPHONE_SESSION == action) {
            LogBus.log("MyvuService -> Headphone/peripheral audio session active (MediaSession ready without glasses scan)")
            applyIdleResourceState(true)
            reclaimMediaButtonPriorityIfIdle(force = true)
            refreshNotification()
            return START_STICKY
        }

        if (Intent.ACTION_MEDIA_BUTTON == action) {
            val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? KeyEvent
            }
            if (event != null) {
                handleMediaKeyEvent(event)
            }
            return START_STICKY
        }

        if (ACTION_RETRY_CONNECTION == action) {
            LogBus.log("MyvuService -> Retrying connection from notification action")
            Prefs.setAutoReconnectEnabled(this, true)
            connection?.clearLastError()
            val mac = Prefs.targetMac(this).trim()
                .takeUnless { it.isEmpty() || it.equals(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC, ignoreCase = true) }
            if (mac != null) connection?.start(mac) else connection?.startAutoSearch()
            return START_STICKY
        }

        if (ACTION_START == action || action == null) {
            val userInitiated = intent?.getBooleanExtra(EXTRA_USER_INITIATED, false) == true
            if (userInitiated) {
                Prefs.setAutoReconnectEnabled(this, true)
            } else if (!Prefs.autoReconnectEnabled(this)) {
                LogBus.log("MyvuService -> Passive start ignored because auto-reconnect is disabled")
                stopSelf(startId)
                return START_NOT_STICKY
            }

            val rawMac = if (intent != null && intent.hasExtra(EXTRA_MAC)) {
                intent.getStringExtra(EXTRA_MAC)?.trim()
            } else {
                Prefs.targetMac(this).trim()
            }
            val mac = rawMac?.takeUnless {
                it.isEmpty() || it.equals(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC, ignoreCase = true)
            }
            if (!mac.isNullOrEmpty()) {
                connection?.start(mac)
            } else {
                // No valid MAC supplied -> discover the glasses over BLE (auto search).
                connection?.startAutoSearch()
            }
        }
        return START_REDELIVER_INTENT
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        LogBus.warn("MyvuService -> Foreground service timeout reached (startId=$startId, type=$fgsType), stopping")
        try {
            BluetoothDeviceManager.getInstance(this).stopScanning()
        } catch (e: Exception) {
            LogBus.warn("MyvuService -> stopScanning on FGS timeout failed: ${e.message}")
        }
        connection?.stop()
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!Prefs.autoReconnectEnabled(this)) {
            LogBus.log("MyvuService: Task removed but auto-reconnect disabled by user — not restarting service")
            return
        }
        LogBus.log("MyvuService: Task removed from Recents — ensuring service stays alive")
        try {
            com.myvu.client.core.ServiceKeepAliveHelper.ensureServiceRunning(applicationContext)
        } catch (e: Throwable) {
            LogBus.error("MyvuService: Failed to restart on task removed", e)
        }
    }

    private fun startInForeground(status: String): Boolean {
        val n = buildNotification(status, showRetry = false)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                val fgsType = if (hasMic) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                }
                startForeground(NOTIFICATION_ID, n, fgsType)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            true
        } catch (e: SecurityException) {
            LogBus.warn("MyvuService -> FGS type permission fallback: ${e.message}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startForeground(
                        NOTIFICATION_ID,
                        n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                    true
                } catch (inner: Exception) {
                    LogBus.error("MyvuService -> Failed to enter foreground", inner)
                    false
                }
            } else {
                false
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                LogBus.warn("MyvuService -> FGS start not allowed from background: ${e.message}")
            } else {
                LogBus.error("MyvuService -> startForeground failed", e)
            }
            false
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Conexión con gafas",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantiene activo el enlace Bluetooth con las gafas MYVU y dispositivos"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(channel)
    }

    private fun buildNotification(status: String, showRetry: Boolean): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ConnectActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("MYVU Bluetooth Hub")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(open)
            .setOngoing(true)

        if (showRetry) {
            val retryIntent = Intent(this, MyvuService::class.java).apply {
                action = ACTION_RETRY_CONNECTION
            }
            val retryPending = PendingIntent.getService(
                this,
                RETRY_REQUEST_CODE,
                retryIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(
                Notification.Action.Builder(
                    null,
                    "Reintentar",
                    retryPending
                ).build()
            )
        }

        return builder.build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val err = lastError
        val passiveWait = connection?.isWaitingPassiveScan() == true
        val hasNonGlasses = runCatching {
            BluetoothDeviceManager.getInstance(this).hasConnectedHeadphones()
        }.getOrDefault(false)
        val text = when {
            passiveWait && lastState != ConnectionState.READY -> "En espera pasiva (bajo consumo)"
            err != null && lastState != ConnectionState.READY -> err.userMessage
            lastState != ConnectionState.READY && hasNonGlasses -> "Dispositivo Bluetooth activo"
            else -> describe(lastState)
        }
        val showRetry = err != null && lastState != ConnectionState.READY && !passiveWait
        nm.notify(NOTIFICATION_ID, buildNotification(text, showRetry))
    }

    internal fun applyIdleResourceState(hasConnectedDevice: Boolean) {
        val connActive = connection?.isConnectingOrReady() == true
        val keepMediaActive = connActive || hasConnectedDevice
        try {
            mediaSession?.isActive = keepMediaActive
            if (keepMediaActive) {
                claimMediaButtonPriorityIfIdle()
            } else {
                mediaPriorityClaimedForSession = false
            }
        } catch (t: Throwable) {
            LogBus.trace("MyvuService -> MediaSession isActive update ignored: ${t.message}")
        }
        if (!hasConnectedDevice && !connActive) {
            TextToSpeechHelper.shutdown()
        }
    }

    internal fun reclaimMediaButtonPriorityIfIdle(force: Boolean = false) {
        if (force) {
            mediaPriorityClaimedForSession = false
        }
        claimMediaButtonPriorityIfIdle()
    }

    private fun claimMediaButtonPriorityIfIdle() {
        if (mediaPriorityClaimedForSession) return
        val session = mediaSession ?: return
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am?.isMusicActive == true) {
            mediaPriorityClaimedForSession = true
            return
        }
        mediaPriorityClaimedForSession = true
        runCatching {
            // Brief STATE_PLAYING -> STATE_PAUSED transition registers MYVU as Android's idle MediaButtonSession
            // without interrupting active music playback or waking the audio DAC.
            session.setPlaybackState(buildPlaybackState(PlaybackState.STATE_PLAYING))
            mainHandler.postDelayed({
                runCatching {
                    mediaSession?.setPlaybackState(buildPlaybackState(PlaybackState.STATE_PAUSED))
                }
            }, 120L)
        }
    }

    override fun onStateChanged(state: ConnectionState) {
        lastState = state
        if (state == ConnectionState.READY) {
            lastError = null
        }
        val hasAny = BluetoothDeviceManager.getInstance(this).hasAnyConnectedDevice()
        applyIdleResourceState(hasAny)
        refreshNotification()
    }

    override fun onErrorChanged(error: AppError?) {
        lastError = error
        refreshNotification()
    }

    /** The bound API the UI drives. */
    fun connection(): ConnectionManager? {
        return connection
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    internal fun handleMediaKeyEvent(event: KeyEvent): Boolean {
        if (SystemClock.uptimeMillis() < suppressMediaButtonUntilMs) {
            LogBus.log("Media key suppressed (loop guard): keyCode=${event.keyCode} action=${event.action} device=${event.deviceId} src=${event.source}")
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Origen del evento: ayuda a distinguir teclas AVRCP de las gafas de las generadas por la propia app.
            LogBus.diag("Media key in: keyCode=${event.keyCode} device=${event.deviceId} src=${event.source} eventTime=${event.eventTime} ${com.myvu.client.core.WearState.describe()}")
        }

        val supported = when (event.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
            KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST -> true
            else -> false
        }
        if (!supported) return false
        if (event.action == KeyEvent.ACTION_UP) return true
        if (event.action != KeyEvent.ACTION_DOWN) return false

        LogBus.log("Bluetooth media key event received: keyCode=${event.keyCode}")

        val bdm = BluetoothDeviceManager.getInstance(this)
        val glassesReady = connection?.state == ConnectionState.READY

        // Route to HeadphoneGestureManager when glasses aren't ready OR when a
        // non-glasses device (headphones or generic BT) is marked as Primary.
        if (!glassesReady || bdm.isPrimaryDeviceHeadphones()) {
            if (HeadphoneGestureManager.getInstance(this).onHeadsetButtonEvent(event.keyCode, event.action)) {
                return true
            }
        }

        when (event.keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                val now = SystemClock.uptimeMillis()
                mainHandler.removeCallbacks(hookRunnable)
                if (now - lastHookTime < 450L) {
                    hookTapCount++
                } else {
                    hookTapCount = 1
                }
                lastHookTime = now
                mainHandler.postDelayed(hookRunnable, 350L)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                LogBus.log("Bluetooth media key NEXT -> SWIPE_FORWARD")
                connection?.executeGesture(GlassGesture.SWIPE_FORWARD, event.keyCode)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                LogBus.log("Bluetooth media key PREVIOUS -> SWIPE_BACKWARD")
                connection?.executeGesture(GlassGesture.SWIPE_BACKWARD, event.keyCode)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                connection?.executeGesture(GlassGesture.SWIPE_FORWARD, event.keyCode)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                connection?.executeGesture(GlassGesture.SWIPE_BACKWARD, event.keyCode)
                return true
            }
            KeyEvent.KEYCODE_VOICE_ASSIST,
            KeyEvent.KEYCODE_ASSIST -> {
                if (GeminiAudioRouter.isLiveSessionActive()) {
                    GeminiAudioRouter.stopSession(this, "media_voice_assist_toggle")
                    return true
                }
                connection?.executeGesture(GlassGesture.LONG_PRESS, event.keyCode)
                return true
            }
        }
        return false
    }

    private fun buildPlaybackState(state: Int): PlaybackState {
        return PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_FAST_FORWARD or
                    PlaybackState.ACTION_REWIND or
                    PlaybackState.ACTION_STOP
            )
            .setState(state, 0L, 1.0f)
            .build()
    }

    private fun setupMediaSession() {
        try {
            val session = MediaSession(this, "MyvuGlassesMediaSession")
            session.setPlaybackToLocal(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            session.setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? KeyEvent
                    } ?: return super.onMediaButtonEvent(mediaButtonIntent)

                    return if (handleMediaKeyEvent(event)) {
                        true
                    } else {
                        super.onMediaButtonEvent(mediaButtonIntent)
                    }
                }

                override fun onPlay() {
                    LogBus.log("MediaSession.onPlay (external controller)")
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                }

                override fun onPause() {
                    LogBus.log("MediaSession.onPause (external controller)")
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                }

                override fun onSkipToNext() {
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
                }

                override fun onSkipToPrevious() {
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                }

                override fun onFastForward() {
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
                }

                override fun onRewind() {
                    handleMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_REWIND))
                }

                override fun onStop() {
                    if (GeminiAudioRouter.isLiveSessionActive()) {
                        GeminiAudioRouter.stopSession(this@MyvuService, "media_session_stop")
                    }
                }
            })

            session.setPlaybackState(buildPlaybackState(PlaybackState.STATE_PAUSED))

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                session.setMediaButtonBroadcastReceiver(
                    ComponentName(this@MyvuService, MediaButtonReceiver::class.java)
                )
            } else {
                val mediaButtonIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
                    setClass(this@MyvuService, MediaButtonReceiver::class.java)
                }
                val pendingIntent = PendingIntent.getBroadcast(
                    this,
                    0,
                    mediaButtonIntent,
                    PendingIntent.FLAG_IMMUTABLE
                )
                @Suppress("DEPRECATION")
                session.setMediaButtonReceiver(pendingIntent)
            }
            @Suppress("DEPRECATION")
            session.setFlags(
                MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
            )

            // Inicia inactiva hasta que exista algún dispositivo Bluetooth conectado.
            session.isActive = false
            mediaSession = session
            LogBus.log("MyvuService: MediaSession initialized (idle until device connected)")
        } catch (e: Throwable) {
            LogBus.error("MyvuService: Failed to initialize MediaSession", e)
        }
    }

    override fun onDestroy() {
        LogBus.log("service stopping")
        mainHandler.removeCallbacksAndMessages(null)
        if (screenOffReceiverRegistered) {
            try {
                unregisterReceiver(screenOffReceiver)
            } catch (e: Exception) {
                LogBus.trace("MyvuService -> unregisterReceiver ignored: ${e.message}")
            }
            screenOffReceiverRegistered = false
        }
        com.myvu.client.app.feature.TouchGestureManager.releaseBluetoothSco(this)
        TextToSpeechHelper.shutdown()
        ContextualHudWorker.cancel(this)
        try {
            BluetoothDeviceManager.getInstance(this).stopScanning()
        } catch (e: Exception) {
            LogBus.trace("MyvuService -> stopScanning onDestroy ignored: ${e.message}")
        }
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (ignored: Throwable) {
            LogBus.trace("MyvuService -> MediaSession release onDestroy ignored: ${ignored.message}")
        }
        mediaPriorityClaimedForSession = false
        mediaSession = null
        serviceInstance = null
        active = null
        connection?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START: String = "com.myvu.client.START"
        const val ACTION_START_HEADPHONE_SESSION: String = "com.myvu.client.START_HEADPHONE_SESSION"
        const val ACTION_STOP: String = "com.myvu.client.STOP"
        const val ACTION_RETRY_CONNECTION: String = "com.myvu.client.RETRY_CONNECTION"
        const val EXTRA_MAC: String = "mac"
        const val EXTRA_USER_INITIATED: String = "user_initiated"

        private const val CHANNEL_ID = "myvu_connection"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_REQUEST_CODE = 102

        @Volatile
        private var suppressMediaButtonUntilMs: Long = 0L

        @Volatile
        private var serviceInstance: WeakReference<MyvuService>? = null

        @Volatile
        private var active: ConnectionManager? = null

        @JvmStatic
        fun activeConnection(): ConnectionManager? {
            return active
        }

        @JvmStatic
        fun reclaimMediaSessionPriority() {
            val svc = serviceInstance?.get() ?: return
            svc.mainHandler.post {
                svc.applyIdleResourceState(true)
                svc.reclaimMediaButtonPriorityIfIdle(force = true)
            }
        }

        @JvmStatic
        fun syncIdleResources(hasConnectedDevice: Boolean) {
            serviceInstance?.get()?.applyIdleResourceState(hasConnectedDevice)
        }

        @JvmStatic
        fun suppressExternalMediaButtonLoop(windowMs: Long = 250L, block: () -> Unit) {
            suppressMediaButtonUntilMs = SystemClock.uptimeMillis() + windowMs
            block()
        }

        @JvmStatic
        fun dispatchExternalMediaButton(context: Context, event: KeyEvent): Boolean {
            if (SystemClock.uptimeMillis() < suppressMediaButtonUntilMs) return false
            val running = serviceInstance?.get()
            if (running != null) {
                return running.handleMediaKeyEvent(event)
            }
            if (event.action == KeyEvent.ACTION_DOWN &&
                BluetoothDeviceManager.getInstance(context).hasConnectedHeadphones()
            ) {
                return HeadphoneGestureManager.getInstance(context)
                    .onHeadsetButtonEvent(event.keyCode, event.action)
            }
            return false
        }

        @JvmStatic
        fun ensureStartedForHeadphones(context: Context) {
            val running = serviceInstance?.get()
            if (running != null) {
                running.applyIdleResourceState(true)
                running.refreshNotification()
                return
            }
            val appContext = context.applicationContext
            val intent = Intent(appContext, MyvuService::class.java).apply {
                action = ACTION_START_HEADPHONE_SESSION
            }
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (e: Exception) {
                LogBus.warn("MyvuService -> Could not start headphone foreground session: ${e.message}")
            }
        }

        private fun describe(state: ConnectionState): String {
            return when (state) {
                ConnectionState.BONDING -> "Emparejando..."
                ConnectionState.CONNECTING -> "Conectando por BLE..."
                ConnectionState.PAIRING -> "Intercambiando claves..."
                ConnectionState.SESSION -> "Iniciando sesión..."
                ConnectionState.READY -> "Conectado"
                ConnectionState.FAILED -> "Desconectado"
                else -> "En espera"
            }
        }
    }
}
