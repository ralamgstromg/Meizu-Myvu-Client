package com.myvu.client.transport.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Handler
import android.os.ParcelUuid
import com.myvu.client.core.LogBus
import java.util.Locale
import java.util.UUID

@android.annotation.SuppressLint("MissingPermission")
class GlassesScanner(
    private val adapter: BluetoothAdapter,
    private val handler: Handler
) {
    interface Callback {
        fun onFound(device: BluetoothDevice, name: String?)
        fun onTimeout()
        fun onError(reason: String)
    }

    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var callback: Callback? = null
    private var active: Boolean = false
    private var expectedMac: String? = null

    @JvmOverloads
    fun start(
        cb: Callback,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        attemptCount: Int = 1,
        targetMac: String? = null,
        initialPairing: Boolean = false,
        useStrictUuidFilter: Boolean = false
    ) {
        this.callback = cb
        this.expectedMac = targetMac?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        val leScanner = adapter.bluetoothLeScanner
        scanner = leScanner
        if (leScanner == null) {
            cb.onError("BLE scanning is unavailable (adapter off?)")
            return
        }

        val sc = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!active) return
                if (matches(result)) {
                    val d = result.device
                    val name = nameOf(result)
                    LogBus.log("found glasses: ${name ?: "(no name)"} ${d.address}")
                    stop()
                    callback?.onFound(d, name)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (!active) return
                stop()
                callback?.onError("BLE scan failed (code $errorCode)")
            }
        }
        scanCallback = sc

        val mode = selectScanMode(attemptCount, initialPairing)
        val filters = buildScanFilters(expectedMac, useStrictUuidFilter)
        val settings = ScanSettings.Builder()
            .setScanMode(mode)
            .build()
        active = true
        try {
            leScanner.startScan(filters, settings, sc)
            LogBus.log("scanning for glasses (mode=$mode, attempt=$attemptCount, filtered=${filters != null})...")
        } catch (e: SecurityException) {
            active = false
            cb.onError("missing the Bluetooth scan permission")
            return
        }
        handler.postDelayed(timeoutRunnable, timeoutMs)
    }

    private val timeoutRunnable = Runnable {
        if (!active) return@Runnable
        val cb = callback
        stop()
        cb?.onTimeout()
    }

    fun stop() {
        handler.removeCallbacks(timeoutRunnable)
        if (active && scanner != null && scanCallback != null) {
            try {
                scanner?.stopScan(scanCallback)
            } catch (ignored: Exception) {
                LogBus.trace("GlassesScanner: stopScan ignored (${ignored.message})")
            }
        }
        active = false
        expectedMac = null
    }

    private fun matches(r: ScanResult): Boolean {
        val target = expectedMac
        if (target != null && r.device?.address?.equals(target, ignoreCase = true) == true) {
            return true
        }
        val name = nameOf(r)
        if (name != null) {
            val u = name.uppercase(Locale.US)
            if (u.contains("MYVU")) return true
        }
        return advertisesGlasses(r)
    }

    private fun nameOf(r: ScanResult): String? {
        val rec = r.scanRecord
        val adv = rec?.deviceName
        if (!adv.isNullOrEmpty()) return adv
        return try {
            r.device.name
        } catch (e: SecurityException) {
            null
        }
    }

    companion object {
        private val ADV_SERVICE: UUID = uuid16(0x0bd3)
        private val GATT_SERVICE: UUID = uuid16(0x0bd1)
        private const val DEFAULT_TIMEOUT_MS: Long = 12000

        /**
         * Por defecto usa SCAN_MODE_LOW_POWER para cuidar batería; solo sube a LOW_LATENCY
         * durante emparejamiento inicial.
         */
        fun selectScanMode(attemptCount: Int, initialPairing: Boolean): Int {
            return if (initialPairing && attemptCount <= 1) {
                ScanSettings.SCAN_MODE_LOW_LATENCY
            } else {
                ScanSettings.SCAN_MODE_LOW_POWER
            }
        }

        /**
         * Construye ScanFilter por MAC si es válida o por UUIDs MYVU (0x0bd3/0x0bd1) en modo estricto;
         * en emparejamiento inicial sin MAC mantiene null para detectar gafas que solo anuncian nombre "MYVU".
         */
        fun buildScanFilters(targetMac: String?, useStrictUuidFilter: Boolean): List<ScanFilter>? {
            val cleanMac = targetMac?.trim()?.uppercase(Locale.US)
            if (!cleanMac.isNullOrEmpty() && BluetoothAdapter.checkBluetoothAddress(cleanMac)) {
                return listOf(ScanFilter.Builder().setDeviceAddress(cleanMac).build())
            }
            if (useStrictUuidFilter) {
                return listOf(
                    ScanFilter.Builder().setServiceUuid(ParcelUuid(ADV_SERVICE)).build(),
                    ScanFilter.Builder().setServiceUuid(ParcelUuid(GATT_SERVICE)).build()
                )
            }
            return null
        }

        /** True when the advertisement carries a MYVU service UUID (0x0bd3 advertising, 0x0bd1 GATT). */
        fun advertisesGlasses(r: ScanResult): Boolean {
            val uuids = r.scanRecord?.serviceUuids ?: return false
            return uuids.any { it.uuid == ADV_SERVICE || it.uuid == GATT_SERVICE }
        }

        private fun uuid16(i: Int): UUID {
            return UUID.fromString(String.format(Locale.US, "0000%04x-0000-1000-8000-00805f9b34fb", i))
        }
    }
}
