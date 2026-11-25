package com.myvu.client.service

import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.ServiceKeepAliveHelper

/**
 * Recibe resultados de escaneo BLE pasivo vía PendingIntent (API 26+) cuando el usuario tiene
 * reconexión automática habilitada y un targetMac guardado. Permite despertar la conexión al
 * instante sin mantener escaneo activo ni temporizadores frecuentes.
 */
class PassiveBleScanReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (!Prefs.autoReconnectEnabled(context)) {
            LogBus.trace("PassiveBleScanReceiver: auto-reconnect disabled; ignoring")
            return
        }
        val errorCode = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, -1)
        if (errorCode != -1) {
            LogBus.warn("PassiveBleScanReceiver: scan error code=$errorCode")
            return
        }
        val results = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
        } ?: return

        val targetMac = Prefs.targetMac(context).trim()
        val matched = results.firstOrNull { result ->
            val addr = result.device?.address ?: return@firstOrNull false
            targetMac.isNotEmpty() && addr.equals(targetMac, ignoreCase = true)
        } ?: return

        val mac = matched.device?.address ?: return
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) return
        LogBus.bluetooth("Passive BLE scan matched target $mac")

        val active = MyvuService.activeConnection()
        if (active != null) {
            active.onDeviceAclConnected(mac)
        } else {
            ServiceKeepAliveHelper.ensureServiceRunning(context, mac)
        }
    }
}
