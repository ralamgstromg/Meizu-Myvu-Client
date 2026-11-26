package com.myvu.client.ui.devices

import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceRulesTest {
    private fun dev(mac: String, type: BluetoothDeviceType = BluetoothDeviceType.GENERIC, connected: Boolean = false, battery: Int? = null) =
        BluetoothDeviceEntity(macAddress = mac, name = "D-$mac", deviceType = type.name, isConnected = connected, batteryLevel = battery)

    @Test fun glassesUseServiceOthersUseAudioProfiles() {
        assertEquals(ConnectPath.GLASSES_SERVICE, DeviceRules.connectPath(BluetoothDeviceType.SMART_GLASSES))
        assertEquals(ConnectPath.AUDIO_PROFILE, DeviceRules.connectPath(BluetoothDeviceType.HEADPHONES))
        assertEquals(ConnectPath.AUDIO_PROFILE, DeviceRules.connectPath(BluetoothDeviceType.GENERIC))
    }

    @Test fun onlyGlassesNeedDisconnectConfirmationAndConnectOnNearbyTap() {
        assertTrue(DeviceRules.disconnectNeedsConfirm(BluetoothDeviceType.SMART_GLASSES))
        assertFalse(DeviceRules.disconnectNeedsConfirm(BluetoothDeviceType.HEADPHONES))
        assertTrue(DeviceRules.nearbyTapConnects(BluetoothDeviceType.SMART_GLASSES))
        assertFalse(DeviceRules.nearbyTapConnects(BluetoothDeviceType.HEADPHONES))
    }

    @Test fun configureRoutesByType() {
        assertEquals(ConfigureTarget.GLASSES, DeviceRules.configureTarget(BluetoothDeviceType.SMART_GLASSES))
        assertEquals(ConfigureTarget.HEADPHONES, DeviceRules.configureTarget(BluetoothDeviceType.HEADPHONES))
        assertEquals(ConfigureTarget.HEADPHONES, DeviceRules.configureTarget(BluetoothDeviceType.GENERIC))
    }

    @Test fun unknownTypeFallsBackToGeneric() {
        assertEquals(BluetoothDeviceType.GENERIC, DeviceRules.typeOf(dev("A").copy(deviceType = "???")))
    }

    @Test fun rowsHideNearbyDevicesAlreadyPairedCaseInsensitive() {
        val rows = DeviceRules.buildRows(listOf(dev("aa:bb")), listOf(dev("AA:BB"), dev("CC:DD")), scanning = false)
        assertEquals(1, rows.filterIsInstance<DeviceRow.Paired>().size)
        assertEquals(listOf("CC:DD"), rows.filterIsInstance<DeviceRow.Nearby>().map { it.device.macAddress })
    }

    @Test fun emptyStatesDependOnScanning() {
        val idle = DeviceRules.buildRows(emptyList(), emptyList(), scanning = false)
        assertTrue(idle.any { it is DeviceRow.Empty && it.text.contains("Aún no hay") })
        assertTrue(idle.any { it is DeviceRow.Empty && it.text.contains("Buscar") })
        val scanning = DeviceRules.buildRows(emptyList(), emptyList(), scanning = true)
        assertTrue(scanning.any { it is DeviceRow.Empty && it.text == "Buscando…" })
    }

    @Test fun permissionsDependOnSdk() {
        assertTrue(DeviceRules.requiredPermissions(34).contains(android.Manifest.permission.BLUETOOTH_SCAN))
        assertEquals(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION), DeviceRules.requiredPermissions(30))
    }

    @Test fun subtitleShowsStateAndValidBatteryOnly() {
        assertEquals("Conectado · 80%", DeviceRules.subtitle(dev("A", connected = true, battery = 80)))
        assertEquals("Desconectado", DeviceRules.subtitle(dev("A", battery = 500)))
    }
}
