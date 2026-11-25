package com.myvu.client.ui.devices

import android.Manifest
import android.os.Build
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType

/** Filas de la lista de dispositivos. La igualdad por datos evita recomposiciones innecesarias. */
sealed interface DeviceRow {
    data class Header(val title: String) : DeviceRow
    data class Empty(val text: String) : DeviceRow
    data class Paired(val device: BluetoothDeviceEntity) : DeviceRow
    data class Nearby(val device: BluetoothDeviceEntity) : DeviceRow
}

/** Cómo se conecta/desconecta un dispositivo: las gafas usan el servicio de la app; el resto, los perfiles de audio. */
enum class ConnectPath { GLASSES_SERVICE, AUDIO_PROFILE }

enum class ConfigureTarget { GLASSES, HEADPHONES, NONE }

object DeviceRules {

    fun typeOf(device: BluetoothDeviceEntity): BluetoothDeviceType =
        runCatching { BluetoothDeviceType.valueOf(device.deviceType) }.getOrDefault(BluetoothDeviceType.GENERIC)

    fun connectPath(type: BluetoothDeviceType): ConnectPath =
        if (type == BluetoothDeviceType.SMART_GLASSES) ConnectPath.GLASSES_SERVICE else ConnectPath.AUDIO_PROFILE

    /** Desconectar gafas detiene también la reconexión automática: se pide confirmación. */
    fun disconnectNeedsConfirm(type: BluetoothDeviceType): Boolean = type == BluetoothDeviceType.SMART_GLASSES

    fun configureTarget(type: BluetoothDeviceType): ConfigureTarget = when (type) {
        BluetoothDeviceType.SMART_GLASSES -> ConfigureTarget.GLASSES
        BluetoothDeviceType.HEADPHONES -> ConfigureTarget.HEADPHONES
        BluetoothDeviceType.GENERIC -> ConfigureTarget.NONE
    }

    /**
     * Las gafas se vinculan por BLE + ECDH en ConnectionManager; un `createBond()` clásico nunca termina para ellas,
     * así que tocar unas gafas cercanas las "conecta" en vez de emparejarlas.
     */
    fun nearbyTapConnects(type: BluetoothDeviceType): Boolean = type == BluetoothDeviceType.SMART_GLASSES

    fun buildRows(paired: List<BluetoothDeviceEntity>, nearby: List<BluetoothDeviceEntity>, scanning: Boolean): List<DeviceRow> {
        val pairedMacs = paired.map { it.macAddress.uppercase() }.toSet()
        val others = nearby.filter { it.macAddress.uppercase() !in pairedMacs }
        return buildList {
            add(DeviceRow.Header("Mis dispositivos"))
            if (paired.isEmpty()) add(DeviceRow.Empty("Aún no hay dispositivos emparejados"))
            paired.forEach { add(DeviceRow.Paired(it)) }
            add(DeviceRow.Header("Cercanos"))
            if (others.isEmpty()) add(DeviceRow.Empty(if (scanning) "Buscando…" else "Pulsa «Buscar dispositivos»"))
            others.forEach { add(DeviceRow.Nearby(it)) }
        }
    }

    /** Permisos necesarios para buscar y conectar según la versión de Android. */
    fun requiredPermissions(sdkInt: Int = Build.VERSION.SDK_INT): List<String> =
        if (sdkInt >= Build.VERSION_CODES.S) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun subtitle(device: BluetoothDeviceEntity): String {
        val state = if (device.isConnected) "Conectado" else "Desconectado"
        val battery = device.batteryLevel?.takeIf { it in 0..100 }?.let { " · $it%" } ?: ""
        return state + battery
    }
}
