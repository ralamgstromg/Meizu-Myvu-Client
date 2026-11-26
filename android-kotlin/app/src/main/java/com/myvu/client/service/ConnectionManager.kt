package com.myvu.client.service

import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.myvu.client.ai.AiConversation
import com.myvu.client.app.AppLayer
import com.myvu.client.app.GlassesEventHandler
import com.myvu.client.app.InboundRouter
import com.myvu.client.app.RelaySession
import com.myvu.client.app.feature.AiProtocol
import com.myvu.client.app.feature.ClockSync
import com.myvu.client.app.feature.GlassGesture
import com.myvu.client.app.feature.SystemSettings
import com.myvu.client.app.feature.Teleprompter
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.app.feature.Trackpad
import com.myvu.client.core.GlassesConfig
import com.myvu.client.core.Hex
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.errors.AppError
import com.myvu.client.core.errors.attempt
import com.myvu.client.crypto.StarryCrypto
import com.myvu.client.hud.ContextualHudWorker
import com.myvu.client.nav.FusedLocationSource
import com.myvu.client.nav.NavSession
import com.myvu.client.protocol.AbilityReply
import com.myvu.client.protocol.InitBurst
import com.myvu.client.protocol.MsgType
import com.myvu.client.protocol.Relay
import com.myvu.client.protocol.RelayMessage
import com.myvu.client.protocol.Session
import com.myvu.client.protocol.link.DeviceId
import com.myvu.client.protocol.link.DeviceInfo
import com.myvu.client.protocol.link.LinkCommands
import com.myvu.client.protocol.link.LinkMessage
import com.myvu.client.protocol.link.LinkProtocol
import com.myvu.client.transport.Transport
import com.myvu.client.transport.TransportListener
import com.myvu.client.transport.ble.BlePackets
import com.myvu.client.transport.ble.BlePairing
import com.myvu.client.transport.ble.BleTransport
import com.myvu.client.transport.ble.GlassesScanner
import com.myvu.client.transport.bt.RfcommTransport
import com.myvu.client.weather.WeatherSync
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Deque
import java.util.Locale
import java.util.UUID

/**
 * Owns the connection to the glasses and every piece of protocol state.
 *
 * THREADING: all protocol state lives on the single "myvu-conn" thread, so
 * nothing in protocol/ or app/ needs locking. Transports post inbound payloads
 * here; the UI posts outbound requests here.
 *
 * TWO TRANSPORTS RUN AT ONCE, and the order is not a preference:
 *
 *  1. BLE first. The glasses' classic radio does not answer a page until BLE has
 *     brought them up -- a cold createBond just times out after ~13s with no
 *     ACL. BLE carries the ECDH bond and, crucially, is the ONLY place the
 *     app-relay's address is announced (CMD_SPP_SERVER_UUID_SYNC), because the
 *     glasses regenerate that UUID every session.
 *  2. RFCOMM second, to that per-session UUID. This is the link that actually
 *     carries app traffic; the fixed "channel 13" in early captures answered the
 *     handshake but never ACKed a single app message.
 *
 * Each transport runs its own independent RunAsOne session (see RelaySession).
 */
class ConnectionManager(
    context: Context,
    private val listener: Listener?
) : BleTransport.Listener, RelaySupervisor.Delegate {

    fun interface Listener {
        fun onStateChanged(state: ConnectionState)
        fun onErrorChanged(error: AppError?) {}
    }

    private val context: Context = context.applicationContext

    private val connThread: HandlerThread = HandlerThread("myvu-conn").apply { start() }
    private val conn: Handler = Handler(connThread.looper)

    private val _stateFlow = MutableStateFlow(ConnectionState.IDLE)
    val stateFlow: StateFlow<ConnectionState> = _stateFlow.asStateFlow()

    private val _lastErrorFlow = MutableStateFlow<AppError?>(null)
    val lastErrorFlow: StateFlow<AppError?> = _lastErrorFlow.asStateFlow()

    private var sessionStartTimeMs: Long = 0L

    var state: ConnectionState
        get() = _stateFlow.value
        private set(s) {
            val old = _stateFlow.value
            if (s == ConnectionState.READY && old != ConnectionState.READY) {
                sessionStartTimeMs = android.os.SystemClock.elapsedRealtime()
            } else if (s != ConnectionState.READY) {
                sessionStartTimeMs = 0L
            }
            if (s != old) LogBus.diag("ConnectionManager state $old -> $s")
            _stateFlow.value = s
            listener?.onStateChanged(s)
        }

    fun state(): ConnectionState = state

    fun isConnectingOrReady(): Boolean {
        return state == ConnectionState.CONNECTING ||
            state == ConnectionState.PAIRING ||
            state == ConnectionState.SESSION ||
            state == ConnectionState.READY
    }

    fun isWaitingPassiveScan(): Boolean = passiveScanRegistered && state != ConnectionState.READY

    fun clearLastError() {
        if (_lastErrorFlow.value != null) {
            _lastErrorFlow.value = null
            listener?.onErrorChanged(null)
        }
    }

    private fun publishError(error: AppError?) {
        _lastErrorFlow.value = error
        listener?.onErrorChanged(error)
    }

    fun connectedUptimeMs(): Long {
        if (state == ConnectionState.READY && sessionStartTimeMs > 0L) {
            return android.os.SystemClock.elapsedRealtime() - sessionStartTimeMs
        }
        return 0L
    }

    private var targetMac: String? = null
    private var device: BluetoothDevice? = null
    private var ownId: ByteArray? = null
    private var ownMac: String? = null
    private var sessionId: String? = null

    private var ble: BleTransport? = null
    private var pairing: BlePairing? = null
    /** BLE discovery for the "auto search" connect path; null unless searching. */
    private var scanner: GlassesScanner? = null
    private var glassesInfoVal: DeviceInfo? = null
    @Volatile
    private var passiveScanRegistered = false

    fun glassesInfo(): DeviceInfo? = glassesInfoVal

    /**
     * NOT final: a reconnect must start from a fresh sequencer. The glasses
     * track the last received msgId and discard anything that looks stale, so
     * reusing this across connections would make the second session's traffic
     * be silently dropped.
     */
    private var bleSession = RelaySession()

    private var rfcomm: RfcommTransport? = null
    private var rfSession: RelaySession? = null
    /** Learned over BLE; the address of the real app-relay channel. */
    private var sppUuidVal: String? = null
    @Volatile
    private var sppServerOpen: Boolean = false

    fun sppUuid(): String? = sppUuidVal
    fun isSppServerOpen(): Boolean = sppServerOpen

    /** True from the moment we open the relay socket until its session is ready. */
    private var relayEstablishing = false

    private var lastTimeSyncSentAt = 0L

    private var lastSppServerClosedAt: Long = 0L
    @Volatile
    private var isRelayFeatureActive: Boolean = false

    @Volatile
    private var highPerfActive: Boolean = false

    private val bleIdleSettleRunnable = Runnable {
        if (state == ConnectionState.READY && !highPerfActive) {
            setBlePriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)
        }
    }

    private val audioConnectRunnable = Runnable {
        if (state == ConnectionState.READY) {
            connectAudioProfiles()
        }
    }

    fun setRelayFeatureActive(active: Boolean) {
        isRelayFeatureActive = active
        if (active) {
            wakeRelay(force = true)
        }
    }

    private fun setBlePriority(priority: Int) {
        ble?.requestConnectionPriority(priority)
    }

    private fun scheduleBleIdleSettle(delayMs: Long = BLE_IDLE_SETTLE_MS) {
        conn.removeCallbacks(bleIdleSettleRunnable)
        conn.postDelayed(bleIdleSettleRunnable, delayMs)
    }

    fun setHighPerformanceBle(high: Boolean) {
        if (high) {
            highPerfActive = true
            conn.removeCallbacks(bleIdleSettleRunnable)
            setBlePriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        } else {
            highPerfActive = false
            if (state == ConnectionState.READY) {
                setBlePriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
                scheduleBleIdleSettle(BLE_POST_INTERACTION_SETTLE_MS)
            }
        }
    }

    private var supervisor: RelaySupervisor? = null

    private class PendingAction(
        val actionJson: String,
        val targetPkg: String,
        val sourcePkg: String
    )

    private val pendingNotifications: Deque<PendingAction> = ArrayDeque()

    /** Last notification sent to the glasses: the same text within the window is not shown twice. */
    private var lastShownNotification: String? = null
    private var lastShownNotificationAt = 0L

    /**
     * Connects the standard HFP/A2DP audio profiles so the glasses light their
     * own "phone connected" indicator. Released on teardown to keep idle RAM/IPC zero.
     */
    private var audioProfiles: AudioProfiles? = null
    private var audioProfilesAttempted = false

    /**
     * The ECDH material from the BLE bond, retained so we can push an updated
     * DeviceInfo (WRITE_SWITCH_INFO) when the audio profiles connect after the
     * bond -- the btStatus in the first DeviceInfo is only ACL-level, since the
     * profiles come up seconds later.
     */
    private var bondKey: ByteArray? = null
    private var bondIv: ByteArray? = null
    private var bondMode = 0
    /** Last btStatus we told the glasses; suppresses redundant re-sends. */
    private var lastSentBtStatus = LinkCommands.BTSTATUS_DEFAULT

    /** Answers glasses-initiated requests (launch-app, time sync, AI triggers). */
    private val inbound: InboundRouter = InboundRouter { actionJson, targetPkg, sourcePkg ->
        sendActionNow(actionJson, targetPkg, sourcePkg)
    }

    fun inboundRouter(): InboundRouter = inbound

    /** Glasses input policy: AI button, wake word, touchpad gestures, weather and battery requests. */
    private val events = GlassesEventHandler(context, inbound, object : GlassesEventHandler.Delegate {
        override fun wakeRelay() { supervisor?.wake(force = true) }
        override fun triggerAi(triggerCode: Int) {
            setHighPerformanceBle(true)
            conn.postDelayed({ if (state == ConnectionState.READY) setHighPerformanceBle(false) }, 12_000L)
            ai().onTrigger(triggerCode)
        }
        // Never create the conversation just to close it.
        override fun pageClosed() {
            setHighPerformanceBle(false)
            ai?.onPageClosed()
        }
        override fun refreshWeather() { weather().refresh() }
        override fun updateBattery(battery: Int, isCharging: Boolean) { updateGlassesBattery(battery, isCharging) }
        override fun sendAction(actionJson: String) { this@ConnectionManager.sendAction(actionJson) }
    })

    fun executeGesture(gesture: GlassGesture, rawCode: Int = gesture.code, eventTime: Long = -1L) {
        events.handleGesture(gesture, rawCode, eventTime)
    }

    fun connHandler(): Handler = conn

    private var lastBatteryUpdateTime: Long = 0L

    private val batteryQueryTask = object : Runnable {
        override fun run() {
            if (state == ConnectionState.READY) {
                val elapsedSinceUpdate = System.currentTimeMillis() - lastBatteryUpdateTime
                // Glasses proactively push battery updates via sync_glass_battery_info.
                // Only poll get_device_info as safety fallback if no update was received for > 45 minutes.
                if (elapsedSinceUpdate >= 45 * 60 * 1000L) {
                    queryBatteryInfo(force = true)
                }
                conn.postDelayed(this, 30 * 60 * 1000L) // 30 min periodic safety check
            }
        }
    }

    @JvmOverloads
    fun queryBatteryInfo(force: Boolean = false) {
        if (state == ConnectionState.READY) {
            val elapsed = System.currentTimeMillis() - lastBatteryUpdateTime
            // If battery info is known and fresh (<15 minutes), skip polling to save glasses battery & RFCOMM traffic
            if (!force && glassesInfoVal != null && elapsed < 15 * 60 * 1000L) {
                return
            }
            try {
                sendActionNow(SystemSettings.query("get_device_info"))
            } catch (e: Exception) {
                LogBus.error("could not query battery info", e)
            }
        }
    }

    @JvmOverloads
    fun updateGlassesBattery(battery: Int, isCharging: Boolean = false) {
        if (battery < 0 || battery > 100) return
        lastBatteryUpdateTime = System.currentTimeMillis()
        conn.post {
            val current = glassesInfoVal
            if (current == null) {
                glassesInfoVal = DeviceInfo("", "", "", "5001", "MYVU", battery, 0)
                LogBus.log("glasses battery set: $battery%")
                listener?.onStateChanged(state)
            } else if (current.battery != battery) {
                glassesInfoVal = DeviceInfo(
                    current.btMac, current.companyId,
                    current.categoryId, current.modelId, current.name,
                    battery, current.btStatus
                )
                LogBus.diag("glasses battery updated: $battery%")
                listener?.onStateChanged(state)
            }
        }
        try {
            val target = glassesInfoVal?.btMac?.takeIf { it.isNotBlank() } ?: Prefs.targetMac(context)
            BluetoothDeviceManager.getInstance(context).updateGlassesBatteryLevel(target, battery)
        } catch (e: Exception) {
            LogBus.warn("ConnectionManager -> Could not propagate glasses battery to DB: ${e.message}")
        }
    }

    fun start(mac: String) {
        conn.post {
            val normalizedNewMac = mac.trim().uppercase()
            val normalizedOldMac = targetMac?.trim()?.uppercase()

            if (state != ConnectionState.IDLE && state != ConnectionState.FAILED) {
                if (normalizedOldMac == normalizedNewMac && normalizedNewMac.isNotEmpty()) {
                    LogBus.trace("connect ignored: already $state for target $mac")
                    listener?.onStateChanged(state)
                    return@post
                } else {
                    LogBus.log("ConnectionManager -> Switching device from $normalizedOldMac to $normalizedNewMac: disconnecting previous device first")
                    cancelReconnect()
                    teardown()
                    state = ConnectionState.IDLE
                }
            }
            userStopped = false
            clearLastError()
            Prefs.setAutoReconnectEnabled(context, true)
            cancelReconnect()
            targetMac = normalizedNewMac
            if (normalizedNewMac.isNotEmpty()) {
                Prefs.setTargetMac(context, normalizedNewMac)
            }
            beginConnect()
        }
    }

    /**
     * The "auto search" connect path: scan for a MYVU device over BLE, then
     * connect to whatever we find -- so the user doesn't have to know the MAC.
     * Falls back to a bonded MYVU device if none is advertising (they may be
     * bonded but asleep; the page attempt will wake or fail cleanly).
     */
    fun startAutoSearch() {
        conn.post {
            if (state != ConnectionState.IDLE && state != ConnectionState.FAILED) {
                LogBus.trace("auto-search ignored: already $state")
                listener?.onStateChanged(state)
                return@post
            }
            userStopped = false
            clearLastError()
            Prefs.setAutoReconnectEnabled(context, true)
            cancelReconnect()
            beginAutoSearch()
        }
    }

    private fun beginAutoSearch() {
        if (userStopped || !Prefs.autoReconnectEnabled(context)) {
            LogBus.log("auto-search aborted: auto-reconnect disabled by user")
            cancelReconnect()
            state = ConnectionState.IDLE
            return
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (adapter == null) {
            failHard("Sin adaptador Bluetooth en este dispositivo")
            return
        }
        if (!adapter.isEnabled) {
            failHard("Bluetooth apagado: enciéndelo y reintenta")
            return
        }
        // Reuse CONNECTING: the pairing overlay already reads this as
        // "Searching for your glasses", which is exactly what we're doing.
        state = ConnectionState.CONNECTING
        if (scanner == null) scanner = GlassesScanner(adapter, conn)
        scanner?.start(
            cb = object : GlassesScanner.Callback {
                override fun onFound(device: BluetoothDevice, name: String?) {
                    conn.post { connectTo(device.address) }
                }

                override fun onTimeout() {
                    conn.post {
                        val bonded = firstBondedGlasses(adapter)
                        if (bonded != null) {
                            LogBus.log(
                                "no advertisement seen; trying the bonded glasses ${bonded.address}"
                            )
                            connectTo(bonded.address)
                        } else {
                            failHard(
                                "No se encontraron tus gafas MYVU. Asegúrate de que estén encendidas y cerca."
                            )
                        }
                    }
                }

                override fun onError(reason: String) {
                    conn.post { failHard("Error al buscar gafas: $reason") }
                }
            },
            initialPairing = true
        )
    }

    /** Adopt a discovered/bonded MAC and run the normal connect flow. */
    private fun connectTo(mac: String) {
        if (state != ConnectionState.CONNECTING) return // cancelled meanwhile
        targetMac = mac
        Prefs.setTargetMac(context, mac)
        beginConnect()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun firstBondedGlasses(adapter: BluetoothAdapter): BluetoothDevice? {
        try {
            for (d in adapter.bondedDevices) {
                val n = d.name
                if (n != null && n.uppercase(Locale.US).contains("MYVU")) return d
            }
        } catch (e: SecurityException) {
            LogBus.warn("ConnectionManager -> Missing BLUETOOTH_CONNECT reading bonded devices: ${e.message}")
        }
        return null
    }

    fun stop() {
        conn.post {
            userStopped = true
            Prefs.setAutoReconnectEnabled(context, false)
            cancelReconnect()
            teardown()
            clearLastError()
            state = ConnectionState.IDLE
        }
    }

    /**
     * Cleanly disconnects the current glasses and disables all their services
     * to allow an immediate clean switch to another device.
     */
    fun disconnectForSwitch(onComplete: (() -> Unit)? = null) {
        conn.post {
            LogBus.log("ConnectionManager -> disconnectForSwitch: releasing current device session & services")
            cancelReconnect()
            teardown()
            clearLastError()
            state = ConnectionState.IDLE
            onComplete?.invoke()
        }
    }

    fun shutdown() {
        stop()
        connThread.quitSafely()
    }

    private fun teardown() {
        scanner?.stop()
        stopPassiveScan()
        conn.removeCallbacks(batteryQueryTask)
        conn.removeCallbacks(bleIdleSettleRunnable)
        conn.removeCallbacks(audioConnectRunnable)
        highPerfActive = false
        ContextualHudWorker.cancel(context)
        // Release any ongoing Bluetooth SCO audio channel
        TouchGestureManager.releaseBluetoothSco(context)
        // Fully release AI conversation (executor threads + TTS engine binding)
        ai?.shutdown()
        ai = null
        // Release weather sync
        weather?.stop()
        weather = null
        // Release navigation session
        nav?.stop()
        nav = null
        supervisor?.stop()
        supervisor = null
        closeRelay()
        ble?.close()
        ble = null
        pairing?.cancel()
        pairing = null
        sppUuidVal = null
        sppServerOpen = false
        // Bond keys are per-session; a new BLE bond derives fresh ones. Drop them
        // so a late profile-state event can't resend with a stale key.
        bondKey = null
        bondIv = null
        lastSentBtStatus = LinkCommands.BTSTATUS_DEFAULT
        audioProfilesAttempted = false

        // Liberar proxies HFP/A2DP y BroadcastReceiver al quedar sin sesión activa para cero consumo en reposo.
        audioProfiles?.close()
        audioProfiles = null

        try {
            BluetoothDeviceManager.getInstance(context).setGlassesConnected(targetMac, false)
        } catch (e: Exception) {
            LogBus.trace("ConnectionManager -> setGlassesConnected(false) ignored: ${e.message}")
        }
    }

    private fun closeRelay() {
        rfcomm?.close()
        rfcomm = null
        rfSession = null
        relayEstablishing = false
        conn.removeCallbacks(relayEstablishTimeout)
    }

    // ------------------------------------------------------------ connect

    private fun beginConnect() {
        if (userStopped || !Prefs.autoReconnectEnabled(context)) {
            LogBus.log("connect aborted: auto-reconnect disabled by user")
            cancelReconnect()
            state = ConnectionState.IDLE
            return
        }
        stopPassiveScan()
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = bm?.adapter
        if (adapter == null) {
            failHard("Sin adaptador Bluetooth en este dispositivo")
            return
        }
        if (!adapter.isEnabled) {
            // El adaptador está apagado: quedar en reposo esperando ACTION_STATE_CHANGED (STATE_ON)
            // sin gastar intentos ni mantener alarmas activas.
            teardown()
            clearLastError()
            reconnectAttempt = 0
            state = ConnectionState.IDLE
            LogBus.log("Bluetooth adapter OFF -- waiting passively for STATE_ON")
            return
        }

        val macStr = localIdentity(adapter)
        ownMac = macStr
        val idBytes = DeviceId.macToBytes(macStr)
        ownId = idBytes
        val sessId = deriveSession(idBytes)
        sessionId = sessId
        LogBus.log("target=$targetMac ownId=${Hex.encode(idBytes)} session=$sessId")

        val target = targetMac ?: run {
            failHard("Dirección MAC de gafas vacía")
            return
        }
        val dev = adapter.getRemoteDevice(target)
        device = dev
        // Diferir AudioProfiles hasta onReady() para no abrir proxies HFP/A2DP ni reintentar cuando BLE falla (status=147).
        // Fresh relay state per connection attempt (see the field comment).
        bleSession = RelaySession()

        state = ConnectionState.CONNECTING
        val bleTrans = BleTransport(context, dev, conn, this)
        ble = bleTrans
        bleTrans.connect()
    }

    /**
     * The identity we advertise. BluetoothAdapter.getAddress() has returned a
     * fixed placeholder since Android 6 for privacy reasons, so this is a
     * stand-in rather than our real MAC. Confirmed on hardware that the glasses
     * accept it -- they only use it to key the session.
     */
    @android.annotation.SuppressLint("HardwareIds")
    private fun localIdentity(adapter: BluetoothAdapter): String {
        val addr = adapter.address
        if (addr == null || addr.isEmpty() || "02:00:00:00:00:00" == addr) {
            return "AA:BB:CC:DD:EE:FF"
        }
        return addr
    }

    // ------------------------------------------------ BleTransport.Listener

    override fun onReady(transport: BleTransport) {
        LogBus.log("BLE link stable -- starting the ECDH bond")
        state = ConnectionState.PAIRING
        if (audioProfiles == null) {
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = bm?.adapter
            val target = targetMac
            if (adapter != null && !target.isNullOrBlank()) {
                audioProfiles = AudioProfiles(context, adapter, target, audioListener)
            }
        }
        // Lectura pasiva del estado HFP/A2DP actual sin lanzar paging clásico simultáneo al handshake ECDH BLE.
        val btStatus = audioProfiles?.currentBtStatus() ?: LinkCommands.BTSTATUS_CONNECTED_ACL
        lastSentBtStatus = btStatus
        val id = ownId ?: return
        val mac = ownMac ?: return
        val p = BlePairing(
            transport, conn, id, mac, DEVICE_NAME, btStatus,
            object : BlePairing.Callback {
                override fun onPaired(glasses: DeviceInfo) {
                    glassesInfoVal = glasses
                    lastBatteryUpdateTime = System.currentTimeMillis()
                    bondKey = pairing?.sharedSecret
                    bondIv = pairing?.iv
                    bondMode = pairing?.encryptMode ?: 0
                    pairing = null
                    establishBleSession()
                }

                override fun onFailed(reason: String) {
                    pairing = null
                    fail("Error en emparejamiento BLE: $reason")
                }
            }
        )
        pairing = p
        p.start()
    }

    override fun onInternalMessage(pkgType: Int, payload: ByteArray) {
        // While the bond is running, the pairing state machine consumes these.
        if (pairing?.onInternalMessage(payload) == true) return

        val msg: LinkMessage = try {
            LinkProtocol.parse(payload)
        } catch (e: Exception) {
            LogBus.trace("internal <- unparseable (${payload.size}B)")
            return
        }

        when (msg.cmd) {
            LinkCommands.CMD_SPP_SERVER_UUID_SYNC -> handleSppUuidSync(msg.data)
            LinkCommands.CMD_SPP_SERVER_REQUEST_CONNECT -> {
                LogBus.log("<- SPP_SERVER_REQUEST_CONNECT (relayEstablishing=$relayEstablishing)")
                handleSppOpenRequest()
            }
            LinkCommands.CMD_SPP_SERVER_REQUEST_STATE_OPEN -> {
                LogBus.log("<- SPP server open (relayEstablishing=$relayEstablishing)")
                handleSppOpenRequest()
            }
            LinkCommands.CMD_SPP_SERVER_REQUEST_STATE_CLOSE -> {
                sppServerOpen = false
                lastSppServerClosedAt = System.currentTimeMillis()
                if (relayEstablishing) {
                    LogBus.log("<- SPP server close while the relay was still establishing -- the glasses shut their SPP server themselves; relay stays passive until they ask for it again")
                    closeRelay()
                    supervisor?.onSppServerClosed()
                } else {
                    LogBus.log("<- SPP server closed by the glasses -- dropping the relay")
                    closeRelay()
                    supervisor?.onSppServerClosed()
                }
            }
            else -> {
                LogBus.trace("internal <- LinkProtocol cmd=${msg.cmd} (${msg.data.size}B)")
            }
        }
    }

    private fun handleSppOpenRequest() {
        val now = System.currentTimeMillis()
        val elapsedSinceClose = now - lastSppServerClosedAt
        if (!isRelayFeatureActive && lastSppServerClosedAt > 0L && elapsedSinceClose < SPP_COOLDOWN_MS) {
            LogBus.trace("<- SPP open request ignored (cooldown: ${elapsedSinceClose}ms / ${SPP_COOLDOWN_MS}ms, no active relay feature)")
            return
        }
        sppServerOpen = true
        // Las gafas aceptan el RFCOMM y cierran su SPP tras el handshake (relay bajo demanda): solo se fuerza
        // el relay cuando una función lo necesita; las peticiones espontáneas no justifican reintentos.
        supervisor?.wake(force = isRelayFeatureActive)
    }

    /**
     * The app relay lives at a random 16-bit UUID the glasses regenerate every
     * session and announce only here. Nothing else tells us where to connect.
     */
    private fun handleSppUuidSync(data: ByteArray) {
        val uuid: String = try {
            LinkProtocol.sppShortUuidToString(data)
        } catch (e: Exception) {
            LogBus.warn("bad SPP UUID payload: ${Hex.encode(data)}")
            return
        }
        if (uuid == sppUuidVal) {
            LogBus.trace("<- SPP_SERVER_UUID_SYNC (unchanged)")
            return
        }
        // A different UUID means a new relay instance: the old socket is dead.
        if (sppUuidVal != null) {
            LogBus.log("relay UUID changed $sppUuidVal -> $uuid")
            closeRelay()
        }
        sppUuidVal = uuid
        sppServerOpen = true
        LogBus.log("<- SPP_SERVER_UUID_SYNC: uuid=$sppUuidVal")
        supervisor?.wake(force = isRelayFeatureActive)
    }

    override fun onExternalMessage(pkgType: Int, payload: ByteArray) {
        routePayload(payload, bleSession, null)
    }

    override fun onDisconnected(reason: String) {
        if (userStopped || !Prefs.autoReconnectEnabled(context)) {
            LogBus.log("BLE disconnected (stopped by user)")
            cancelReconnect()
            teardown()
            clearLastError()
            state = ConnectionState.IDLE
            return
        }
        LogBus.warn("BLE $reason [${powerContext()}]")
        publishError(AppError.Device("Enlace BLE perdido: $reason").report("ConnectionManager"))
        teardown()
        state = ConnectionState.FAILED
        scheduleReconnect("BLE link dropped")
    }

    /** Estado de energía del teléfono al caer el enlace: ayuda a distinguir Doze/ahorro de fallo de radio. */
    private fun powerContext(): String = try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        "doze=${pm?.isDeviceIdleMode} saver=${pm?.isPowerSaveMode} " +
            "batteryOptIgnored=${pm?.isIgnoringBatteryOptimizations(context.packageName)} " +
            com.myvu.client.core.WearState.describe()
    } catch (e: Exception) {
        "power=unknown"
    }

    // ---------------------------------------------------------- reconnect & passive scan

    private var userStopped = !Prefs.autoReconnectEnabled(context)
    private var reconnectAttempt = 0
    private val reconnectRunnable = Runnable {
        if (userStopped || !Prefs.autoReconnectEnabled(context) || state == ConnectionState.READY) return@Runnable
        LogBus.log("reconnecting to the glasses (attempt $reconnectAttempt)")
        beginConnect()
    }

    private fun passiveScanPendingIntent(): PendingIntent {
        val intent = Intent(context, PassiveBleScanReceiver::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, PASSIVE_SCAN_REQUEST_CODE, intent, flags)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startPassiveScanIfPossible() {
        if (passiveScanRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mac = targetMac?.trim()?.uppercase(Locale.US) ?: return
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) return
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val adapter = bm.adapter ?: return
        if (!adapter.isEnabled) return
        val leScanner = adapter.bluetoothLeScanner ?: return
        try {
            val filters = listOf(ScanFilter.Builder().setDeviceAddress(mac).build())
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build()
            leScanner.startScan(filters, settings, passiveScanPendingIntent())
            passiveScanRegistered = true
            LogBus.bluetooth("Registered passive BLE PendingIntent scan for $mac")
        } catch (e: Exception) {
            LogBus.warn("ConnectionManager -> Passive BLE scan skipped: ${e.message}")
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun stopPassiveScan() {
        if (!passiveScanRegistered || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        try {
            bm?.adapter?.bluetoothLeScanner?.stopScan(passiveScanPendingIntent())
        } catch (e: Exception) {
            LogBus.trace("ConnectionManager -> stopPassiveScan ignored: ${e.message}")
        } finally {
            passiveScanRegistered = false
        }
    }

    private fun scheduleReconnect(why: String) {
        if (userStopped || !Prefs.autoReconnectEnabled(context)) {
            LogBus.log("$why -- auto-reconnect disabled by user; skipping reconnect")
            return
        }
        val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        if (bm?.adapter?.isEnabled != true) {
            LogBus.log("$why -- Bluetooth adapter OFF; waiting passively for STATE_ON")
            conn.removeCallbacks(reconnectRunnable)
            reconnectAttempt = 0
            return
        }

        conn.removeCallbacks(reconnectRunnable)
        reconnectAttempt++
        if (reconnectAttempt > MAX_FAST_RECONNECT_ATTEMPTS) {
            // El scan pasivo es solo un disparador extra: si Android no lo entrega (gafas sin anunciarse, Doze)
            // el poll con backoff sigue intentando, nunca se queda esperando para siempre.
            startPassiveScanIfPossible()
        }
        val delay = reconnectDelayMs(reconnectAttempt)
        LogBus.log("$why -- retrying in ${delay / 1000}s (attempt $reconnectAttempt)")
        conn.postDelayed(reconnectRunnable, delay)
    }

    private fun cancelReconnect() {
        conn.removeCallbacks(reconnectRunnable)
        reconnectAttempt = 0
        stopPassiveScan()
    }

    fun onBluetoothAdapterOff() {
        conn.post {
            LogBus.bluetooth("ConnectionManager -> Bluetooth adapter turned OFF; entering zero-power idle wait")
            passiveScanRegistered = false
            conn.removeCallbacks(reconnectRunnable)
            reconnectAttempt = 0
            teardown()
            clearLastError()
            state = ConnectionState.IDLE
        }
    }

    fun onBluetoothAdapterOn() {
        conn.post {
            if (userStopped || !Prefs.autoReconnectEnabled(context) || isConnectingOrReady()) return@post
            val mac = targetMac?.trim()?.ifEmpty { null } ?: Prefs.targetMac(context).trim().ifEmpty { null }
            if (mac != null) {
                targetMac = mac.uppercase(Locale.US)
                reconnectAttempt = 0
                LogBus.bluetooth("ConnectionManager -> Bluetooth adapter ON; resuming BLE connection to $targetMac")
                beginConnect()
            }
        }
    }

    /**
     * Android avisó de un enlace ACL (o scan BLE pasivo) con [mac]. Si son las gafas objetivo y hay
     * auto-reconexión habilitada sin conexión activa, conecta de inmediato en vez de esperar.
     */
    fun onDeviceAclConnected(mac: String) {
        conn.post {
            if (userStopped || !Prefs.autoReconnectEnabled(context)) return@post
            if (isConnectingOrReady()) return@post
            if (!mac.equals(targetMac, ignoreCase = true)) return@post
            LogBus.bluetooth("ACL/BLE signal for target -> reconnecting immediately")
            conn.removeCallbacks(reconnectRunnable)
            beginConnect()
        }
    }

    // ------------------------------------------------------- BLE session

    private fun establishBleSession() {
        state = ConnectionState.SESSION
        sendAbility(bleSession, null)
    }

    // --------------------------------------------------- RFCOMM (relay)

    override fun isRelayConnected(): Boolean {
        if (relayEstablishing) return true // handshake in flight; give it time
        val r = rfcomm
        val s = rfSession
        return r != null && r.isConnected && s != null && s.ready
    }

    fun wakeRelay(force: Boolean = true) {
        sppServerOpen = true
        conn.post { supervisor?.wake(force) }
    }

    override fun canConnectRelay(): Boolean {
        return sppUuidVal != null && sppServerOpen && device != null && !relayEstablishing
    }

    override fun connectRelay() {
        if (relayEstablishing) return
        closeRelay()
        relayEstablishing = true

        val uuidStr = sppUuidVal ?: return
        val dev = device ?: return
        val uuid = UUID.fromString(uuidStr)
        LogBus.log("opening the app relay: RFCOMM -> $uuid")
        val session = RelaySession()
        rfSession = session
        val transport = RfcommTransport(dev, uuid, relayListener, conn)
        rfcomm = transport
        transport.connect()

        conn.postDelayed(relayEstablishTimeout, RELAY_ESTABLISH_TIMEOUT_MS)
    }

    private val relayEstablishTimeout = Runnable {
        if (!relayEstablishing) return@Runnable
        relayEstablishing = false
        if (rfSession?.ready == true) return@Runnable
        LogBus.warn(
            "app relay did not finish its handshake within ${RELAY_ESTABLISH_TIMEOUT_MS / 1000}s -- retrying"
        )
        closeRelay()
        supervisor?.onRelayLost()
    }

    private fun relayEstablished() {
        relayEstablishing = false
        conn.removeCallbacks(relayEstablishTimeout)
    }

    private val relayListener = object : TransportListener {
        override fun onConnected(transport: Transport) {
            LogBus.log("app relay connected -- running its own session handshake")
            // Give the session handshake and init burst a fresh full window from actual socket connection
            conn.removeCallbacks(relayEstablishTimeout)
            conn.postDelayed(relayEstablishTimeout, RELAY_ESTABLISH_TIMEOUT_MS)

            sendAbility(rfSession, transport)
            conn.postDelayed({
                if (rfSession?.authConfirmed != true && rfcomm === transport) {
                    LogBus.log("-> ability handshake retry (session=$sessionId)")
                    sendAbility(rfSession, transport)
                }
            }, 2000L)
        }

        override fun onPayload(transport: Transport, payload: ByteArray) {
            routePayload(payload, rfSession, transport)
        }

        override fun onDisconnected(transport: Transport, cause: Throwable?) {
            relayEstablished()
            if (cause != null) {
                LogBus.warn("app relay lost: ${cause.javaClass.simpleName}: ${cause.message}")
            } else {
                LogBus.diag("app relay closed")
            }
            if (rfcomm === transport) {
                rfcomm = null
                rfSession = null
            }
            supervisor?.onRelayLost()
        }
    }

    // ------------------------------------------- session handshake (both)

    private fun sendAbility(session: RelaySession?, transport: Transport?) {
        if (session == null) return
        val id = ownId ?: return
        val sess = sessionId ?: return
        try {
            val msg = Session.buildAbilityMessage(Hex.encode(id), DEVICE_NAME, sess)
            LogBus.log("-> ability handshake (session=$sess)")
            sendOn(transport, msg)
        } catch (e: Exception) {
            LogBus.error("could not build the ability message", e)
        }
    }

    private fun routePayload(payload: ByteArray, session: RelaySession?, transport: Transport?) {
        if (session == null) return

        if (payload.isNotEmpty() && (payload[0].toInt() and 0xFF) == Session.AUTH_CLASS_BYTE) {
            handleAbilityReply(payload, session, transport)
            return
        }

        val m = Relay.parseFrame(payload)
        if (m == null) {
            LogBus.trace(
                "<- unparsed ${payload.size}B ${Hex.encode(payload, 0, Math.min(32, payload.size))}"
            )
            return
        }
        handleRelayMessage(m, session, transport)
    }

    private fun handleAbilityReply(payload: ByteArray, session: RelaySession, transport: Transport?) {
        val reply: AbilityReply = Session.parseAbilityReply(payload)
        if (session.authConfirmed) {
            LogBus.trace("<- duplicate ability reply ignored")
            return
        }
        session.authConfirmed = true

        LogBus.log("<- ability reply from deviceId=${reply.deviceId}")
        val id = ownId ?: return
        val sess = sessionId ?: return
        try {
            val confirm = Session.buildAuthSuccessMessage(Hex.encode(id), DEVICE_NAME, sess)
            LogBus.log("-> AUTH_SUCCESS")
            sendOn(transport, confirm)
        } catch (e: Exception) {
            LogBus.error("could not build AUTH_SUCCESS", e)
            return
        }
        if (transport != null && bleSession.ready) {
            // BLE already executed the init burst and initialized the launcher.
            // Replaying all 27 init frames over RFCOMM wakes the screen and triggers reconnect loops on Flyme XR.
            session.ready = true
            LogBus.diag("app relay ready (init burst skipped — already completed on BLE)")
            onSessionReady(transport)
        } else {
            conn.postDelayed({ sendInitBurst(session, transport) }, 500)
        }
    }

    private fun handleRelayMessage(m: RelayMessage, session: RelaySession, transport: Transport?) {
        if (m.msgType == MsgType.SEND_SUCCESS) {
            LogBus.trace("<- ack msgId=${m.msgId}${if (transport != null) " [relay]" else " [ble]"}")
            return
        }
        if (m.msgType == MsgType.SEND) {
            session.seq.lastRecvId = m.msgId

            if (isAudioFrame(m.msgBody)) {
                if (m.needCallback != 0) sendOn(transport, session.seq.ackFrame(m))
                ai?.onAudioFrame(m.msgBody)
                if (++audioFrameCount % 200 == 0) {
                    LogBus.trace("received $audioFrameCount glasses mic frames")
                }
                return
            }

            val body = String(m.msgBody, StandardCharsets.UTF_8)
            val logLimit = if (body.contains("sync_glass_event") || body.contains("phonepad") || body.contains("trackpad") || body.contains("key_event")) 1000 else 200
            LogBus.log("<- msgId=${m.msgId} ${truncate(body, logLimit)}")
            if (m.needCallback != 0) sendOn(transport, session.seq.ackFrame(m))
            inbound.handle(body)
            return
        }
        LogBus.trace("<- relay msgType=${m.msgType} msgId=${m.msgId}")
    }

    // --------------------------------------------------------- init burst

    private fun sendInitBurst(session: RelaySession, transport: Transport?) {
        val entries: List<InitBurst.Entry> = try {
            val inputStream: InputStream = context.assets.open(InitBurst.ASSET_NAME)
            val list = InitBurst.load(inputStream)
            inputStream.close()
            list
        } catch (e: Exception) {
            LogBus.error("could not read ${InitBurst.ASSET_NAME}", e)
            return
        }
        LogBus.log(
            "-> init burst (${entries.size} messages${if (transport != null) ", relay)" else ", ble)"}"
        )
        scheduleInitMessage(entries, 0, session, transport)
    }

    private fun scheduleInitMessage(
        entries: List<InitBurst.Entry>,
        index: Int,
        session: RelaySession,
        transport: Transport?
    ) {
        if (index >= entries.size) {
            session.ready = true
            LogBus.log(
                "init burst complete -- ${if (transport != null) "app relay ready" else "BLE session ready"}"
            )
            onSessionReady(transport)
            return
        }
        if (!isUsable(transport)) {
            LogBus.warn(
                "link dropped during the init burst at message $index -- session left incomplete"
            )
            if (transport != null) {
                closeRelay()
                supervisor?.onRelayLost()
            } else {
                fail("BLE init burst did not complete")
            }
            return
        }

        val e = entries[index]
        sendOn(
            transport,
            session.seq.dataFrame(e.msgBody, e.category, e.needCallback, e.appUniteCode)
        )
        conn.postDelayed({
            scheduleInitMessage(entries, index + 1, session, transport)
        }, if (transport != null) 80L else 150L)
    }

    private fun onSessionReady(transport: Transport?) {
        state = ConnectionState.READY
        clearLastError()
        cancelReconnect()
        try {
            BluetoothDeviceManager.getInstance(context).setGlassesConnected(targetMac, true)
        } catch (e: Exception) {
            LogBus.trace("ConnectionManager -> setGlassesConnected(true) ignored: ${e.message}")
        }
        ContextualHudWorker.sync(context)

        if (transport != null) {
            relayEstablished()
        } else {
            // Mantener prioridad BALANCED durante la ráfaga inicial de ajustes y perfil clásico;
            // tras BLE_IDLE_SETTLE_MS pasar a LOW_POWER para ahorrar batería.
            setBlePriority(selectInitialSessionPriority(highPerfActive))
            if (!highPerfActive) {
                scheduleBleIdleSettle(BLE_IDLE_SETTLE_MS)
            }
        }
        // Drain into a local snapshot to prevent re-entrant infinite loops
        val toFlush = ArrayList<PendingAction>()
        while (!pendingNotifications.isEmpty()) {
            val p = pendingNotifications.pollFirst() ?: break
            toFlush.add(p)
        }

        for (p in toFlush) {
            LogBus.log("flushing queued action/notification: ${truncate(p.actionJson, 80)}")
            sendActionNow(p.actionJson, p.targetPkg, p.sourcePkg)
        }

        // applyDefaults sends the full settings burst (language, brightness, volume, etc.).
        // It must run exactly once per physical connection to avoid duplicate messages.
        val bleAlreadyApplied = bleSession.ready && transport != null
        if (!bleAlreadyApplied) {
            applyDefaults()
            // Diferir el arranque de HFP/A2DP hasta después de la ráfaga BLE inicial para evitar colisiones de radio.
            conn.removeCallbacks(audioConnectRunnable)
            conn.postDelayed(audioConnectRunnable, AUDIO_CONNECT_DELAY_MS)
        } else {
            LogBus.log("applyDefaults skipped on relay session — BLE already applied settings")
        }

        if (transport == null) {
            if (supervisor == null) {
                supervisor = RelaySupervisor(conn, this)
                supervisor?.start()
            }
            conn.postDelayed({
                supervisor?.wake(force = shouldForceRelayOnSessionReady(isRelayFeatureActive))
            }, 2500)
        }
    }

    private fun connectAudioProfiles() {
        val dev = device ?: return
        if (audioProfiles != null && !audioProfilesAttempted) {
            audioProfilesAttempted = true
            LogBus.log("ConnectionManager: Auto-connecting Bluetooth Audio profiles (HFP + A2DP)...")
            audioProfiles?.connect(dev)
        }
    }

    private fun applyDefaults() {
        conn.postDelayed({
            attempt("Glasses settings sync: ClockSync") { sendActionNow(ClockSync.build()) }
        }, 100)
        conn.postDelayed({
            attempt("Glasses settings sync: setScreenOffTime") { sendActionNow(SystemSettings.setScreenOffTime(GlassesConfig.getScreenOffTime(context))) }
            attempt("Glasses settings sync: setBrightness") { sendActionNow(SystemSettings.setBrightness(GlassesConfig.getBrightness(context))) }
            attempt("Glasses settings sync: setVolume") { sendActionNow(SystemSettings.setVolume(GlassesConfig.getVolume(context))) }
        }, 250)
        conn.postDelayed({
            attempt("Glasses settings sync: setStandbyPosition") { sendActionNow(SystemSettings.setStandbyPosition(GlassesConfig.getStandbyPosition(context))) }
            attempt("Glasses settings sync: setZenMode") { sendActionNow(SystemSettings.setZenMode(Prefs.zenModeEnabled(context))) }
            attempt("Glasses settings sync: setWearDetection") { sendActionNow(SystemSettings.setWearDetection(Prefs.wearDetectionEnabled(context))) }
            attempt("Glasses settings sync: setMusicTpControl") { sendActionNow(SystemSettings.setMusicTpControl(Prefs.musicTouchPanelEnabled(context))) }
            attempt("Glasses settings sync: setAirMode") { if (Prefs.airModeEnabled(context)) sendActionNow(SystemSettings.setAirMode(true)) }
            attempt("Glasses settings sync: toggleWifi") { sendActionNow(SystemSettings.toggleWifi(Prefs.wifiEnabled(context))) }
            val locale = Prefs.userLocale(context)
            val country = locale.country.ifBlank { "CO" }
            attempt("Glasses settings sync: setLanguage") { sendActionNow(SystemSettings.setLanguage(locale.language, country)) }
            attempt("Glasses settings sync: assistantConfig") {
                sendActionNow(
                    AiProtocol.assistantConfig(
                        Prefs.voiceWakeupEnabled(context),
                        BluetoothDeviceManager.getInstance(context).isActiveListeningEnabledBlocking()
                    ),
                    AiProtocol.PKG,
                    AiProtocol.PKG
                )
            }
        }, 400)
        conn.postDelayed({
            if (Prefs.weatherEnabled(context)) {
                weather().start()
            }
            conn.removeCallbacks(batteryQueryTask)
            conn.post(batteryQueryTask)
        }, 650)
    }

    // ------------------------------------------------- classic audio profiles

    private val audioListener = AudioProfiles.Listener { btStatus ->
        conn.post { onBtStatusChanged(btStatus) }
    }

    private fun onBtStatusChanged(btStatus: Int) {
        if (btStatus == lastSentBtStatus) return
        LogBus.log("BT audio status changed -> ${btStatusName(btStatus)}; updating the glasses")
        resendDeviceInfo(btStatus)
    }

    private fun resendDeviceInfo(btStatus: Int) {
        val key = bondKey ?: return
        val iv = bondIv ?: return
        val mac = ownMac ?: return
        val id = ownId ?: return
        val b = ble ?: return
        if (!b.isConnected) return

        try {
            val info = DeviceInfo.build(
                mac.uppercase(Locale.US), "", CATEGORY_ID, "", DEVICE_NAME, 100, btStatus
            )
            val inner = StarryCrypto.encrypt(info, key, iv, bondMode)
            val wsi = LinkProtocol.writeSwitchInfo(inner, 0)
            val outer = StarryCrypto.encrypt(wsi, key, iv, bondMode)
            val msg = LinkProtocol.build(id, LinkCommands.CMD_WRITE_SWITCH_INFO, outer)
            LogBus.log("-> WRITE_SWITCH_INFO btStatus=${btStatusName(btStatus)} (${msg.size}B)")
            lastSentBtStatus = btStatus
            b.internal()?.sendSingleAcked(msg, BlePackets.PKG_STARRY_DATA) { status ->
                if (status != BlePackets.ACK_SUCCESS) {
                    LogBus.warn("btStatus update was not acked (status=$status)")
                }
            }
        } catch (e: Exception) {
            LogBus.error("could not resend DeviceInfo btStatus", e)
        }
    }

    // --------------------------------------------------------- app layer

    fun sendAction(actionJson: String) {
        sendAction(actionJson, AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun sendAction(actionJson: String, targetPkg: String, sourcePkg: String) {
        conn.post { sendActionNow(actionJson, targetPkg, sourcePkg) }
    }

    private fun sendActionNow(actionJson: String) {
        sendActionNow(actionJson, AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    private fun sendActionNow(actionJson: String, targetPkg: String, sourcePkg: String) {
        if (actionJson.contains("SyncOffSetTime")) {
            val now = System.currentTimeMillis()
            if (now - lastTimeSyncSentAt < 4000L) {
                return
            }
            lastTimeSyncSentAt = now
        }
        // Mirror, test button and queue flush can each send the same notification; show it once.
        AppLayer.notificationKey(actionJson)?.let { key ->
            val now = System.currentTimeMillis()
            if (key == lastShownNotification && now - lastShownNotificationAt < NOTIFICATION_DEDUPE_MS) {
                LogBus.log("duplicate notification for the glasses skipped: ${truncate(key.replace('\u0000', ' '), 80)}")
                return
            }
            lastShownNotification = key
            lastShownNotificationAt = now
        }

        val session = activeSession()
        val transport = activeTransport()

        if (session == null || !session.ready) {
            if (session != null || bleSession.authConfirmed) {
                if (pendingNotifications.size < 10) {
                    pendingNotifications.add(PendingAction(actionJson, targetPkg, sourcePkg))
                    LogBus.log("session establishing -- queued action for delivery once ready: ${truncate(actionJson, 80)}")
                    return
                }
            }
            LogBus.warn("no ready session -- action dropped")
            return
        }
        sendOn(
            transport,
            session.seq.dataFrame(
                session.appLayer.buildSendActionBody(actionJson, targetPkg, sourcePkg)
            )
        )
        LogBus.log(
            "-> action msgId=${session.seq.outId}${if (transport != null) " [relay] " else " [ble] "}${truncate(actionJson, 120)}"
        )
    }

    // ------------------------------------------------------- feature API

    fun openTeleprompter(text: String, title: String) {
        conn.post {
            try {
                setHighPerformanceBle(true)
                sendActionNow(
                    Teleprompter.buildOpen(text, title),
                    AppLayer.PKG_LAUNCHER, AppLayer.PKG_TICI
                )
                conn.postDelayed({
                    try {
                        sendActionNow(
                            Teleprompter.buildContent(text, title),
                            AppLayer.PKG_LAUNCHER, AppLayer.PKG_TICI
                        )
                    } catch (e: Exception) {
                        LogBus.error("teleprompter content failed", e)
                    } finally {
                        conn.postDelayed({ setHighPerformanceBle(false) }, 1200L)
                    }
                }, Teleprompter.OPEN_TO_CONTENT_DELAY_MS)
            } catch (e: Exception) {
                setHighPerformanceBle(false)
                LogBus.error("teleprompter open failed", e)
            }
        }
    }

    fun teleprompterHighlight(index: Int, title: String) {
        try {
            sendAction(
                Teleprompter.buildHighlight(index, title),
                AppLayer.PKG_LAUNCHER, AppLayer.PKG_TICI
            )
        } catch (e: Exception) {
            LogBus.error("teleprompter highlight failed", e)
        }
    }

    // ----------------------------------------------------------- trackpad

    fun trackpadStart() {
        setRelayFeatureActive(true)
        wakeRelay(force = true)
        sendAction(Trackpad.start(), AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun trackpadStop() {
        setRelayFeatureActive(false)
        sendAction(Trackpad.stop(), AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun trackpadClick() {
        sendAction(Trackpad.click(), AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun trackpadDoubleClick() {
        sendAction(Trackpad.doubleClick(), AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun trackpadLongPress() {
        sendAction(Trackpad.longPress(), AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER)
    }

    fun trackpadSwipe(
        direction: Int, startX: Float, startY: Float,
        endX: Float, endY: Float, speedX: Float, speedY: Float
    ) {
        sendAction(
            Trackpad.swipe(direction, startX, startY, endX, endY, speedX, speedY),
            AppLayer.PKG_LAUNCHER, AppLayer.PKG_LAUNCHER
        )
    }

    fun setVolume(value: Int) { safeSend(safeVolume(value)) }
    fun setBrightness(value: Int) { safeSend(safeBrightness(value)) }
    fun toggleWifi(on: Boolean) { safeSend(safeToggleWifi(on)) }
    fun setStandbyPosition(position: Int) { safeSend(safeStandby(position)) }
    fun setZenMode(on: Boolean) { safeSend(safeZen(on)) }
    fun setAirMode(on: Boolean) { safeSend(safeAir(on)) }
    fun setWearDetection(on: Boolean) { safeSend(safeWear(on)) }
    fun setMusicTpControl(on: Boolean) { safeSend(safeMusicTp(on)) }
    fun setScreenOffTime(seconds: Int) { safeSend(safeScreenOff(seconds)) }
    fun setDeviceName(name: String) { safeSend(safeDeviceName(name)) }
    fun setLanguage(language: String, country: String) { safeSend(safeLanguage(language, country)) }
    fun syncTime() { safeSend(safeClockSync()) }
    fun sendRaw(actionJson: String) { sendAction(actionJson) }
    fun askAi(question: String) { ai().askText(question) }

    private fun safeVolume(v: Int): String? = attempt("SystemSettings.setVolume") { SystemSettings.setVolume(v) }
    private fun safeBrightness(v: Int): String? = attempt("SystemSettings.setBrightness") { SystemSettings.setBrightness(v) }
    private fun safeToggleWifi(on: Boolean): String? = attempt("SystemSettings.toggleWifi") { SystemSettings.toggleWifi(on) }
    private fun safeStandby(p: Int): String? = attempt("SystemSettings.setStandbyPosition") { SystemSettings.setStandbyPosition(p) }
    private fun safeZen(on: Boolean): String? = attempt("SystemSettings.setZenMode") { SystemSettings.setZenMode(on) }
    private fun safeAir(on: Boolean): String? = attempt("SystemSettings.setAirMode") { SystemSettings.setAirMode(on) }
    private fun safeWear(on: Boolean): String? = attempt("SystemSettings.setWearDetection") { SystemSettings.setWearDetection(on) }
    private fun safeMusicTp(on: Boolean): String? = attempt("SystemSettings.setMusicTpControl") { SystemSettings.setMusicTpControl(on) }
    private fun safeScreenOff(s: Int): String? = attempt("SystemSettings.setScreenOffTime") { SystemSettings.setScreenOffTime(s) }
    private fun safeDeviceName(n: String): String? = attempt("SystemSettings.setDeviceName") { SystemSettings.setDeviceName(n) }
    private fun safeLanguage(l: String, c: String): String? = attempt("SystemSettings.setLanguage") { SystemSettings.setLanguage(l, c) }
    private fun safeClockSync(): String? = attempt("ClockSync.build") { ClockSync.build() }

    private fun safeSend(actionJson: String?) {
        if (actionJson != null) sendAction(actionJson)
    }

    // ------------------------------------------------------- AI assistant

    private var ai: AiConversation? = null

    fun ai(): AiConversation {
        val existing = ai
        if (existing != null) return existing
        val newAi = AiConversation(context) { actionJson, targetPkg, sourcePkg ->
            sendAction(actionJson, targetPkg, sourcePkg)
        }.apply { condenseHudWhenSpoken = true }
        ai = newAi
        return newAi
    }

    // ------------------------------------------------------------ navigation

    private var weather: WeatherSync? = null

    fun weather(): WeatherSync {
        val existing = weather
        if (existing != null) return existing
        val newWeather = WeatherSync(
            context, conn,
            { actionJson -> sendActionNow(actionJson) },
            FusedLocationSource(context, highAccuracyWhileMoving = false)
        )
        weather = newWeather
        return newWeather
    }

    fun syncWeatherNow() {
        conn.post { weather().start() }
    }

    private var nav: NavSession? = null

    fun nav(): NavSession {
        val existing = nav
        if (existing != null) return existing
        val newNav = NavSession(
            context, conn,
            { actionJson, targetPkg, sourcePkg -> sendAction(actionJson, targetPkg, sourcePkg) },
            FusedLocationSource(context)
        )
        nav = newNav
        return newNav
    }

    fun query(subAction: String) {
        try {
            sendAction(SystemSettings.query(subAction))
        } catch (e: Exception) {
            LogBus.error("query failed", e)
        }
    }

    fun sendTestNotification(title: String, body: String) {
        try {
            sendAction(AppLayer.buildNotificationAction(title, body))
        } catch (e: Exception) {
            LogBus.error("could not build the notification", e)
        }
    }

    private fun activeSession(): RelaySession? {
        val rf = rfSession
        if (rf != null && rf.ready && isRelayConnected()) {
            relayFallbackWarned = false
            return rf
        }
        if (bleSession.ready) {
            if (!relayFallbackWarned) {
                relayFallbackWarned = true
                val msg = "app relay is DOWN -- falling back to BLE. Features that " +
                    "need the relay (nav HUD, teleprompter) may not respond."
                // Sin SPP_SERVER_UUID_SYNC las gafas aún no ofrecen relay: es estado normal, no avería.
                if (sppServerOpen) LogBus.warn(msg) else LogBus.log("$msg (glasses have not offered the relay yet)")
            }
            return bleSession
        }
        return null
    }

    private var relayFallbackWarned = false

    private fun activeTransport(): Transport? {
        val rf = rfSession
        if (rf != null && rf.ready && isRelayConnected()) return rfcomm
        return null
    }

    private fun sendOn(transport: Transport?, payload: ByteArray) {
        if (transport != null) {
            transport.send(payload)
        } else {
            val b = ble
            if (b != null && b.isReady) {
                b.external()?.send(payload, BlePackets.PKG_COMMON_DATA)
            }
        }
    }

    private fun isUsable(transport: Transport?): Boolean {
        return if (transport != null) transport.isConnected else (ble?.isReady == true)
    }

    private fun toDeviceOrPermissionError(why: String): AppError {
        val lower = why.lowercase(Locale.US)
        return if (lower.contains("permis") || lower.contains("permission")) {
            AppError.Permission(null, null)
        } else {
            AppError.Device(why)
        }
    }

    private fun fail(why: String) {
        if (userStopped || !Prefs.autoReconnectEnabled(context)) {
            LogBus.log("$why (stopped by user)")
            cancelReconnect()
            teardown()
            clearLastError()
            state = ConnectionState.IDLE
            return
        }
        val err = toDeviceOrPermissionError(why).report("ConnectionManager")
        publishError(err)
        teardown()
        state = ConnectionState.FAILED
        scheduleReconnect("connection failed")
    }

    private fun failHard(why: String) {
        val err = toDeviceOrPermissionError(why).report("ConnectionManager")
        publishError(err)
        cancelReconnect()
        teardown()
        state = ConnectionState.FAILED
    }

    private var audioFrameCount = 0

    companion object {
        private const val DEVICE_NAME = "MyvuAndroid"
        private const val CATEGORY_ID = "9999"
        private const val SPP_COOLDOWN_MS = 15000L
        private const val RELAY_ESTABLISH_TIMEOUT_MS = 10000L
        private const val RECONNECT_BASE_MS = 2000L
        private const val RECONNECT_MAX_MS = 300000L
        /** Desde este intento se registra además un scan BLE pasivo; el poll con backoff nunca se detiene. */
        internal const val MAX_FAST_RECONNECT_ATTEMPTS = 2
        private const val BLE_IDLE_SETTLE_MS = 3000L
        private const val BLE_POST_INTERACTION_SETTLE_MS = 1500L
        private const val AUDIO_CONNECT_DELAY_MS = 1200L
        /** Same notification text inside this window is sent once. Matches the mirror's own 3 s dedupe. */
        private const val NOTIFICATION_DEDUPE_MS = 3000L
        private const val PASSIVE_SCAN_REQUEST_CODE = 8842

        private val AUDIO_MARKER = "\"code\":109".toByteArray(StandardCharsets.US_ASCII)

        /** Backoff exponencial 2s, 4s, 8s … con techo de 5 min; sin límite de intentos. */
        internal fun reconnectDelayMs(attempt: Int): Long =
            Math.min(RECONNECT_MAX_MS, RECONNECT_BASE_MS * (1L shl Math.min(7, Math.max(0, attempt - 1))))

        fun selectInitialSessionPriority(highPerfActive: Boolean): Int {
            return if (highPerfActive) {
                BluetoothGatt.CONNECTION_PRIORITY_HIGH
            } else {
                BluetoothGatt.CONNECTION_PRIORITY_BALANCED
            }
        }

        fun shouldForceRelayOnSessionReady(relayFeatureActive: Boolean): Boolean = relayFeatureActive

        private fun deriveSession(id: ByteArray): String {
            val v = ((id[id.size - 2].toInt() and 0xFF) shl 8) or (id[id.size - 1].toInt() and 0xFF)
            return v.toString()
        }

        private fun btStatusName(s: Int): String {
            return when (s) {
                LinkCommands.BTSTATUS_CONNECTED_ACL -> "ACL"
                LinkCommands.BTSTATUS_CONNECTED_HFP -> "HFP"
                LinkCommands.BTSTATUS_CONNECTED_A2DP -> "A2DP"
                else -> s.toString()
            }
        }

        private fun truncate(s: String?, n: Int): String {
            if (s == null) return "null"
            return if (s.length <= n) s else s.substring(0, n) + "..."
        }

        private fun isAudioFrame(body: ByteArray): Boolean {
            if (body.size < AUDIO_MARKER.size) return false
            outer@ for (i in 0..body.size - AUDIO_MARKER.size) {
                for (j in AUDIO_MARKER.indices) {
                    if (body[i + j] != AUDIO_MARKER[j]) continue@outer
                }
                return true
            }
            return false
        }
    }
}
