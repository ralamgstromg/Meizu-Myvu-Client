package com.myvu.client.ui.devices

import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TotalDisconnectHelper
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.MyvuService
import com.myvu.client.service.ServiceWatchdogReceiver
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BluetoothStatus(val missingPermissions: List<String> = emptyList(), val enabled: Boolean = true) {
    val ready: Boolean get() = missingPermissions.isEmpty() && enabled
}

/** Estado y acciones de la lista de dispositivos; lo comparten la pantalla completa y el panel inferior. */
class DevicesViewModel(app: Application) : AndroidViewModel(app) {

    private val mgr = BluetoothDeviceManager.getInstance(app)

    private val _status = MutableStateFlow(BluetoothStatus())
    val status: StateFlow<BluetoothStatus> = _status

    val rows: StateFlow<List<DeviceRow>> =
        combine(mgr.getAllDevicesFlow(), mgr.unbondedDiscoveredDevices, mgr.isScanning) { paired, nearby, scanning ->
            DeviceRules.buildRows(paired, nearby, scanning)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceRules.buildRows(emptyList(), emptyList(), false))

    val heroDevice: StateFlow<BluetoothDeviceEntity?> =
        mgr.getAllDevicesFlow()
            .map { paired ->
                paired.firstOrNull { it.isConnected && it.isPrimary }
                    ?: paired.firstOrNull { it.isConnected }
                    ?: paired.firstOrNull { it.isPrimary }
                    ?: paired.firstOrNull()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val scanning: StateFlow<Boolean> = mgr.isScanning

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private fun say(text: String) { _messages.tryEmit(text) }

    fun refreshStatus() {
        val app = getApplication<Application>()
        val missing = DeviceRules.requiredPermissions()
            .filter { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }
        val enabled = app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        _status.value = BluetoothStatus(missing, enabled)
        if (_status.value.ready) mgr.syncPairedDevices()
    }

    fun toggleScan() {
        if (mgr.isScanning.value) {
            mgr.stopScanning()
        } else {
            mgr.startScanning()
            if (!mgr.isScanning.value) say("No se pudo iniciar la búsqueda")
        }
    }

    fun stopScanIfRunning() { if (mgr.isScanning.value) mgr.stopScanning() }

    fun onBondResult(bonded: Boolean, failedWhileBonding: Boolean) {
        when {
            bonded -> { say("Dispositivo emparejado"); mgr.syncPairedDevices() }
            failedWhileBonding -> say("No se pudo emparejar el dispositivo")
        }
    }

    fun connect(d: BluetoothDeviceEntity) {
        val app = getApplication<Application>()
        when (DeviceRules.connectPath(DeviceRules.typeOf(d))) {
            ConnectPath.GLASSES_SERVICE -> {
                val macToConnect = d.macAddress.takeUnless {
                    it.equals(BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC, ignoreCase = true)
                }.orEmpty()
                val intent = Intent(app, MyvuService::class.java)
                    .setAction(MyvuService.ACTION_START)
                    .putExtra(MyvuService.EXTRA_MAC, macToConnect)
                    .putExtra(MyvuService.EXTRA_USER_INITIATED, true)
                ContextCompat.startForegroundService(app, intent)
                say("Conectando con ${d.name}…")
            }
            ConnectPath.AUDIO_PROFILE -> viewModelScope.launch {
                mgr.connectDeviceWithCleanSwitch(d) { ok -> say(if (ok) "Conectado a ${d.name}" else "No se pudo conectar a ${d.name}") }
            }
        }
    }

    fun disconnect(d: BluetoothDeviceEntity) {
        val app = getApplication<Application>()
        when (DeviceRules.connectPath(DeviceRules.typeOf(d))) {
            ConnectPath.GLASSES_SERVICE -> {
                Prefs.setAutoReconnectEnabled(app, false)
                ServiceWatchdogReceiver.cancelWatchdog(app)
                TouchGestureManager.releaseBluetoothSco(app)
                MyvuService.activeConnection()?.stop()
                mgr.setGlassesConnected(d.macAddress, false)
                if (!mgr.hasConnectedHeadphones()) {
                    app.stopService(Intent(app, MyvuService::class.java))
                }
                say("Desconectado de ${d.name}")
            }
            ConnectPath.AUDIO_PROFILE -> {
                mgr.disconnectAudioDevice(d.macAddress)
                say("Desconectado de ${d.name}")
            }
        }
    }

    fun pair(d: BluetoothDeviceEntity) {
        if (DeviceRules.nearbyTapConnects(DeviceRules.typeOf(d))) connect(d)
        else say(if (mgr.pairDevice(d.macAddress)) "Emparejando…" else "No se pudo iniciar el emparejamiento")
    }

    fun makePrimary(d: BluetoothDeviceEntity) {
        viewModelScope.launch { mgr.setPrimaryDevice(d.macAddress); say("${d.name} es el principal") }
    }

    fun forget(d: BluetoothDeviceEntity) {
        val removed = mgr.unpairDevice(d.macAddress)
        LogBus.bluetooth("Forget ${d.macAddress}: $removed")
        say(if (removed) "Dispositivo olvidado" else "No se pudo olvidar el dispositivo")
    }

    fun disconnectAll() {
        TotalDisconnectHelper.performTotalDisconnect(getApplication())
    }

    override fun onCleared() { stopScanIfRunning() }
}
