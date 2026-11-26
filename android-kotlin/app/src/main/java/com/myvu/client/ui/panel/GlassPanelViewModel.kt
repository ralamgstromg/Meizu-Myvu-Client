package com.myvu.client.ui.panel

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.ai.AiProvider
import com.myvu.client.app.feature.NavCommands
import com.myvu.client.core.GlassesConfig
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TotalDisconnectHelper
import com.myvu.client.core.errors.AppError
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.database.AppDatabase
import com.myvu.client.database.NoteRepository
import com.myvu.client.database.ReminderRepository
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.ConnectionManager
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MirrorNotificationListener
import com.myvu.client.service.MyvuService
import com.myvu.client.ui.device.DeviceNotificationTester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RecentItem(val title: String, val detail: String)

data class PanelUiState(
    val connection: ConnectionState = ConnectionState.IDLE,
    val lastError: AppError? = null,
    val battery: Int? = null,
    val glassesInfo: String? = null,
    val mac: String = "",
    val pairing: Boolean = false,
    val masterService: Boolean = true,
    val wifi: Boolean = false,
    val zen: Boolean = false,
    val wear: Boolean = false,
    val musicTp: Boolean = false,
    val air: Boolean = false,
    val mirror: Boolean = false,
    val standby: Int = 0,
    val activeDeviceName: String? = null,
    val activeDeviceConnected: Boolean = false,
    val activeDeviceType: BluetoothDeviceType = BluetoothDeviceType.GENERIC,
    val aiProvider: String = "",
    val accessibilityEnabled: Boolean = true,
    val notes: List<RecentItem> = emptyList(),
    val reminders: List<RecentItem> = emptyList()
) {
    val connected: Boolean get() = connection == ConnectionState.READY
}

/** Acciones de navegación/sistema que la UI debe ejecutar (el ViewModel no abre pantallas). */
sealed interface PanelEvent {
    data object OpenChat : PanelEvent
    data class OpenTeleprompterNote(val content: String) : PanelEvent
    data object OpenNotificationAccess : PanelEvent
    data object RequestDozeExemption : PanelEvent
}

/**
 * Estado y comandos del panel de las gafas. Se enlaza al servicio mientras la pantalla está visible
 * ([bind]/[unbind]) y reenvía cada acción solo si la conexión está lista (si no, cae al modo teléfono).
 */
class GlassPanelViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(PanelUiState())
    val state: StateFlow<PanelUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _events = MutableSharedFlow<PanelEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<PanelEvent> = _events.asSharedFlow()

    private val ctx get() = getApplication<Application>()
    private var service: MyvuService? = null
    private var bound = false
    private var stateJob: Job? = null
    private var devicesJob: Job? = null
    private var calibrationIc = 0

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as MyvuService.LocalBinder).getService()
            bound = true
            val conn = service?.connection()
            if (conn != null) {
                observe(conn)
                if (conn.state() == ConnectionState.READY && conn.glassesInfo()?.battery == null) conn.queryBatteryInfo()
            } else {
                _state.update { it.copy(connection = ConnectionState.IDLE, lastError = null) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            bound = false
        }
    }

    private fun observe(conn: ConnectionManager) {
        stateJob?.cancel()
        stateJob = viewModelScope.launch {
            combine(conn.stateFlow, conn.lastErrorFlow) { s, err -> s to err }.collect { (s, err) ->
                val info = conn.glassesInfo()
                _state.update {
                    it.copy(
                        connection = s,
                        lastError = err,
                        battery = info?.battery,
                        glassesInfo = if (s == ConnectionState.READY) info?.toString() else null
                    )
                }
            }
        }
    }

    fun bind() {
        if (!bound) ctx.bindService(Intent(ctx, MyvuService::class.java), serviceConnection, 0)
        if (devicesJob == null) devicesJob = viewModelScope.launch {
            BluetoothDeviceManager.getInstance(ctx).getAllDevicesFlow().collect { devices ->
                val active = devices.find { it.isConnected && it.isPrimary }
                    ?: devices.find { it.isConnected }
                    ?: devices.find { it.isPrimary }
                    ?: devices.firstOrNull()
                val candidateMac = active?.takeIf {
                    it.deviceType == BluetoothDeviceType.SMART_GLASSES.name &&
                        !it.macAddress.equals(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC, ignoreCase = true)
                }?.macAddress
                _state.update {
                    it.copy(
                        activeDeviceName = active?.name,
                        activeDeviceConnected = active?.isConnected == true,
                        activeDeviceType = active?.let { d -> runCatching { BluetoothDeviceType.valueOf(d.deviceType) }.getOrNull() } ?: BluetoothDeviceType.GENERIC,
                        mac = if (it.mac.isEmpty() && candidateMac != null) candidateMac else it.mac
                    )
                }
            }
        }
        refreshLocal()
    }

    fun unbind() {
        stateJob?.cancel(); stateJob = null
        devicesJob?.cancel(); devicesJob = null
        if (bound) { ctx.unbindService(serviceConnection); bound = false; service = null }
    }

    /** Lo que depende de Prefs/BD/sistema: se relee al abrir y al volver. */
    fun refreshLocal() {
        val provider = AiProvider.fromId(Prefs.aiProvider(ctx)).label
        _state.update {
            it.copy(
                mac = it.mac.ifEmpty {
                    Prefs.targetMac(ctx).takeUnless { m ->
                        m.equals(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC, ignoreCase = true)
                    }.orEmpty()
                },
                masterService = Prefs.autoReconnectEnabled(ctx),
                wifi = Prefs.wifiEnabled(ctx), zen = Prefs.zenModeEnabled(ctx), wear = Prefs.wearDetectionEnabled(ctx),
                musicTp = Prefs.musicTouchPanelEnabled(ctx), air = Prefs.airModeEnabled(ctx),
                mirror = MirrorNotificationListener.isEnabled(ctx) && Prefs.mirrorEnabled(ctx),
                standby = GlassesConfig.getStandbyPosition(ctx),
                aiProvider = provider,
                accessibilityEnabled = AutoSendAccessibilityService.isAccessibilityServiceEnabled(ctx)
            )
        }
        viewModelScope.launch {
            val notes = withContext(Dispatchers.IO) { NoteRepository(ctx).getAllNotes().take(2) }
            val reminders = withContext(Dispatchers.IO) {
                ReminderRepository(ctx).getPendingReminders().filter { it.triggerAt > System.currentTimeMillis() }.take(2)
            }
            val dateFmt = java.text.SimpleDateFormat("dd/MM HH:mm", Prefs.userLocale(ctx))
            _state.update {
                it.copy(
                    notes = notes.map { n ->
                        val date = if (n.updatedAt > 0) dateFmt.format(java.util.Date(n.updatedAt)) else ""
                        RecentItem(
                            n.title.ifBlank { if (n.type == "VOICE") "Nota de voz" else "Nota sin título" },
                            listOf(n.body, date).filter { s -> s.isNotBlank() }.joinToString(" • ").ifEmpty { "Sin contenido" }
                        )
                    },
                    reminders = reminders.map { r ->
                        RecentItem(r.title.ifBlank { r.body.ifBlank { "Recordatorio" } }, PanelRules.reminderTime(r.triggerAt))
                    }
                )
            }
        }
    }

    private fun say(text: String) { _messages.tryEmit(text) }

    /** Conexión lista: la mayoría de comandos solo tienen sentido entonces. */
    private fun ready(): ConnectionManager? {
        val conn = service?.connection()
        if (bound && conn?.state() == ConnectionState.READY) return conn
        LogBus.warn("Panel: gafas no conectadas todavía")
        return null
    }

    fun setMac(value: String) = _state.update { it.copy(mac = value) }

    fun retryConnection() {
        service?.connection()?.clearLastError()
        connect()
    }

    fun connect() {
        Prefs.setAutoReconnectEnabled(ctx, true)
        _state.update { it.copy(masterService = true, lastError = null) }
        viewModelScope.launch {
            val primary = BluetoothDeviceManager.getInstance(ctx).getPrimaryDevice()
            val input = PanelRules.parseMac(_state.value.mac)
            // Primario no-gafas y sin MAC escrita: conectar ese dispositivo de audio.
            if (input == MacInput.Auto && primary != null && primary.deviceType != BluetoothDeviceType.SMART_GLASSES.name) {
                BluetoothDeviceManager.getInstance(ctx).connectDeviceWithCleanSwitch(primary) { ok ->
                    say(if (ok) "Conectado a ${primary.name}" else "No se pudo conectar a ${primary.name}")
                }
                return@launch
            }
            if (input == MacInput.Invalid) {
                say("La dirección MAC no es válida (formato AA:BB:CC:DD:EE:FF)")
                return@launch
            }
            // Sin MAC: búsqueda automática. Una MAC guardada puede estar obsoleta si se reemparejaron las gafas.
            val mac = (input as? MacInput.Valid)?.mac ?: ""
            Prefs.setTargetMac(ctx, mac)
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, MyvuService::class.java)
                    .setAction(MyvuService.ACTION_START)
                    .putExtra(MyvuService.EXTRA_MAC, mac)
                    .putExtra(MyvuService.EXTRA_USER_INITIATED, true)
            )
            _events.tryEmit(PanelEvent.RequestDozeExemption)
            bind()
            _state.update { it.copy(pairing = true) }
        }
    }

    fun disconnect() {
        _state.update { it.copy(masterService = false, pairing = false) }
        TotalDisconnectHelper.performTotalDisconnect(ctx) { _state.update { it.copy(connection = ConnectionState.IDLE, lastError = null) } }
    }

    fun setMasterService(on: Boolean) {
        if (on) { LogBus.log("Panel: activando servicios en segundo plano"); connect(); say("Servicios en segundo plano activados") }
        else disconnect()
    }

    fun cancelPairing() { disconnect() }
    fun dismissPairing() = _state.update { it.copy(pairing = false) }

    // --- Interruptores del sistema: se guardan siempre y se envían solo si hay conexión.
    fun setWifi(on: Boolean) { Prefs.setWifiEnabled(ctx, on); _state.update { it.copy(wifi = on) }; ready()?.toggleWifi(on) }
    fun setZen(on: Boolean) { Prefs.setZenModeEnabled(ctx, on); _state.update { it.copy(zen = on) }; ready()?.setZenMode(on) }
    fun setWear(on: Boolean) { Prefs.setWearDetectionEnabled(ctx, on); _state.update { it.copy(wear = on) }; ready()?.setWearDetection(on) }
    fun setMusicTp(on: Boolean) { Prefs.setMusicTouchPanelEnabled(ctx, on); _state.update { it.copy(musicTp = on) }; ready()?.setMusicTpControl(on) }
    fun setAir(on: Boolean) { Prefs.setAirModeEnabled(ctx, on); _state.update { it.copy(air = on) }; ready()?.setAirMode(on) }

    fun setMirror(on: Boolean) {
        if (on && !MirrorNotificationListener.isEnabled(ctx)) {
            _state.update { it.copy(mirror = false) }
            _events.tryEmit(PanelEvent.OpenNotificationAccess)
            return
        }
        Prefs.setMirrorEnabled(ctx, on)
        _state.update { it.copy(mirror = on) }
        LogBus.log("Panel: espejo de notificaciones ${if (on) "ON" else "OFF"}")
    }

    fun setStandby(pos: Int) {
        GlassesConfig.setStandbyPosition(ctx, pos)
        _state.update { it.copy(standby = pos) }
        service?.connection()?.takeIf { bound && it.state() == ConnectionState.READY }?.setStandbyPosition(pos)
    }

    fun syncTime() { ready()?.syncTime() }
    fun deviceInfo() { ready()?.query("get_device_info") }
    fun refreshBattery() { ready()?.queryBatteryInfo(force = true) }

    fun sendTestNotification(title: String, body: String) {
        val nTitle = title.ifBlank { "Notificación" }
        val nBody = if (body.isBlank() && title.isBlank()) "Hola desde MYVU Client" else body
        viewModelScope.launch {
            val devices = withContext(Dispatchers.IO) { AppDatabase.getInstance(ctx).bluetoothDeviceDao().getAllDevices() }
            val primaryMac = Prefs.primaryDeviceMac(ctx)
            val target: BluetoothDeviceEntity? =
                devices.firstOrNull { it.isConnected && it.isPrimary }
                    ?: devices.firstOrNull { it.isConnected }
                    ?: devices.firstOrNull { it.macAddress == primaryMac }
                    ?: devices.firstOrNull { it.isPrimary }
            val mode = DeviceNotificationMode.fromId(target?.notificationMode ?: DeviceNotificationMode.BOTH.name)
            val msg = DeviceNotificationTester.run(
                ctx, mode, hudTitle = nTitle, hudBody = nBody,
                speech = "Notificación de prueba: $nTitle. $nBody", audioIcon = "🎧"
            )
            LogBus.log(msg)
            say(msg)
        }
    }

    fun askAi(question: String) {
        val conn = ready()
        if (conn == null) { _events.tryEmit(PanelEvent.OpenChat); return }
        if (question.isNotBlank()) conn.askAi(question)
    }

    fun teleprompter(text: String) {
        val content = text.ifBlank { "Hola desde MYVU Client." }
        val conn = ready()
        if (conn == null) _events.tryEmit(PanelEvent.OpenTeleprompterNote(content)) else conn.openTeleprompter(content, "Prompter")
    }

    fun navStart(destination: String) {
        val conn = ready()
        if (conn == null) { say("📱 Navegación en el teléfono: ${destination.ifBlank { "Demo Road" }}"); return }
        if (destination.isBlank()) {
            try {
                conn.sendAction(
                    NavCommands.buildStart(1, 1000, 1000, 120, "Demo Road", 300, "0", 0, 1, 0, 0, 0, false, false),
                    NavCommands.LAUNCH_TARGET_PKG, NavCommands.SOURCE_PKG
                )
            } catch (e: Exception) { LogBus.error("nav HUD failed", e) }
        } else conn.nav().start(destination)
    }

    fun navStop() { ready()?.nav()?.stop() }

    fun navNextCalibration() {
        calibrationIc = if (calibrationIc >= 16) 1 else calibrationIc + 1
        ready()?.nav()?.sendCalibrationFrame(calibrationIc, "ic=$calibrationIc")
    }

    override fun onCleared() { unbind() }
}
