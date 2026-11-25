package com.myvu.client.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.myvu.client.app.feature.GlassGesture
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.core.errors.AppError
import com.myvu.client.health.HealthService
import com.myvu.client.hud.ContextualHudWorker
import com.myvu.client.ui.ConnectActivity
import java.lang.ref.WeakReference

/**
 * Holds the glasses connection for as long as the user wants it up.
 *
 * A foreground service is not optional here: the link must survive the app
 * being backgrounded and the screen locking, and the glasses drop the app relay
 * (then re-request it) whenever the phone side goes quiet.
 */
class MyvuService : Service(), ConnectionManager.Listener {

    private var connection: ConnectionManager? = null
    private var mediaSession: MediaSession? = null
    private var screenOffReceiverRegistered = false
    private var lastState: ConnectionState = ConnectionState.IDLE
    private var lastError: AppError? = null

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                LogBus.log("MyvuService -> Screen off detected: releasing Bluetooth SCO audio and stopping scans")
                com.myvu.client.app.feature.TouchGestureManager.releaseBluetoothSco(this@MyvuService)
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
            } catch (e: Throwable) {
                LogBus.trace("MyvuService -> MediaSession release on stop: ${e.message}")
            }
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

        if (!startInForeground("Conectando...")) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (Intent.ACTION_MEDIA_BUTTON == action && intent != null) {
            val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? android.view.KeyEvent
            }
            if (event != null && event.action == android.view.KeyEvent.ACTION_DOWN) {
                mediaSession?.controller?.dispatchMediaButtonEvent(event)
            }
            return START_STICKY
        }

        if (ACTION_RETRY_CONNECTION == action) {
            LogBus.log("MyvuService -> Retrying connection from notification action")
            Prefs.setAutoReconnectEnabled(this, true)
            connection?.clearLastError()
            val mac = Prefs.targetMac(this).trim().ifEmpty { null }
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

            val mac = if (intent != null && intent.hasExtra(EXTRA_MAC)) {
                intent.getStringExtra(EXTRA_MAC)?.trim()?.ifEmpty { null }
            } else {
                Prefs.targetMac(this).trim().ifEmpty { null }
            }
            if (!mac.isNullOrEmpty()) {
                connection?.start(mac)
            } else {
                // No MAC supplied -> discover the glasses over BLE (auto search).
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
            description = "Mantiene activo el enlace Bluetooth con las gafas MYVU"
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
            .setContentTitle("MYVU glasses")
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
        val text = when {
            passiveWait && lastState != ConnectionState.READY -> "En espera pasiva (bajo consumo)"
            err != null && lastState != ConnectionState.READY -> err.userMessage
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
        } catch (t: Throwable) {
            LogBus.trace("MyvuService -> MediaSession isActive update ignored: ${t.message}")
        }
        if (!hasConnectedDevice && !connActive) {
            TextToSpeechHelper.shutdown()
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

    private fun setupMediaSession() {
        try {
            val session = MediaSession(this, "MyvuGlassesMediaSession")
            session.setCallback(object : MediaSession.Callback() {
                private var lastHookTime = 0L
                private var hookTapCount = 0
                private val handler = android.os.Handler(android.os.Looper.getMainLooper())
                private val hookRunnable = Runnable {
                    val count = hookTapCount
                    hookTapCount = 0
                    val gesture = when {
                        count >= 3 -> GlassGesture.TRIPLE_TAP
                        count == 2 -> GlassGesture.DOUBLE_TAP
                        else -> GlassGesture.TAP
                    }
                    LogBus.log("Bluetooth media button -> $gesture (tap count=$count)")
                    connection?.executeGesture(gesture, gesture.code)
                }

                override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, android.view.KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? android.view.KeyEvent
                    } ?: return super.onMediaButtonEvent(mediaButtonIntent)

                    if (event.action != android.view.KeyEvent.ACTION_DOWN) {
                        return true
                    }

                    LogBus.log("Bluetooth media key event received: keyCode=${event.keyCode}")

                    // If glasses are not connected, route directly to HeadphoneGestureManager for Bluetooth earbuds/headphones
                    if (connection?.state != ConnectionState.READY) {
                        val handled = HeadphoneGestureManager.getInstance(this@MyvuService)
                            .onHeadsetButtonEvent(event.keyCode, event.action)
                        if (handled) return true
                    }
                    when (event.keyCode) {
                        android.view.KeyEvent.KEYCODE_HEADSETHOOK,
                        android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            val now = android.os.SystemClock.uptimeMillis()
                            handler.removeCallbacks(hookRunnable)
                            if (now - lastHookTime < 450L) {
                                hookTapCount++
                            } else {
                                hookTapCount = 1
                            }
                            lastHookTime = now
                            handler.postDelayed(hookRunnable, 350L)
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                            LogBus.log("Bluetooth media key NEXT -> SWIPE_FORWARD / DOUBLE_TAP")
                            connection?.executeGesture(GlassGesture.SWIPE_FORWARD, event.keyCode)
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                            LogBus.log("Bluetooth media key PREVIOUS -> SWIPE_BACKWARD / TRIPLE_TAP")
                            connection?.executeGesture(GlassGesture.SWIPE_BACKWARD, event.keyCode)
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                            connection?.executeGesture(GlassGesture.SWIPE_FORWARD, event.keyCode)
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                            connection?.executeGesture(GlassGesture.SWIPE_BACKWARD, event.keyCode)
                            return true
                        }
                        android.view.KeyEvent.KEYCODE_VOICE_ASSIST,
                        android.view.KeyEvent.KEYCODE_ASSIST -> {
                            connection?.executeGesture(GlassGesture.LONG_PRESS, event.keyCode)
                            return true
                        }
                    }
                    return super.onMediaButtonEvent(mediaButtonIntent)
                }
            })

            val state = android.media.session.PlaybackState.Builder()
                .setActions(
                    android.media.session.PlaybackState.ACTION_PLAY or
                    android.media.session.PlaybackState.ACTION_PAUSE or
                    android.media.session.PlaybackState.ACTION_PLAY_PAUSE or
                    android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or
                    android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    android.media.session.PlaybackState.ACTION_FAST_FORWARD or
                    android.media.session.PlaybackState.ACTION_REWIND
                )
                .setState(android.media.session.PlaybackState.STATE_PAUSED, 0L, 1.0f)
                .build()
            session.setPlaybackState(state)

            val mediaButtonIntent = Intent(Intent.ACTION_MEDIA_BUTTON)
            mediaButtonIntent.setClass(this, MyvuService::class.java)
            val pendingIntent = PendingIntent.getService(
                this,
                0,
                mediaButtonIntent,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            )
            session.setMediaButtonReceiver(pendingIntent)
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
        mediaSession = null
        serviceInstance = null
        active = null
        connection?.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START: String = "com.myvu.client.START"
        const val ACTION_STOP: String = "com.myvu.client.STOP"
        const val ACTION_RETRY_CONNECTION: String = "com.myvu.client.RETRY_CONNECTION"
        const val EXTRA_MAC: String = "mac"
        const val EXTRA_USER_INITIATED: String = "user_initiated"

        private const val CHANNEL_ID = "myvu_connection"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_REQUEST_CODE = 102

        @Volatile
        private var serviceInstance: WeakReference<MyvuService>? = null

        @Volatile
        private var active: ConnectionManager? = null

        @JvmStatic
        fun activeConnection(): ConnectionManager? {
            return active
        }

        @JvmStatic
        fun syncIdleResources(hasConnectedDevice: Boolean) {
            serviceInstance?.get()?.applyIdleResourceState(hasConnectedDevice)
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
