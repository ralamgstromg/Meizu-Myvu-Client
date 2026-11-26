package com.myvu.client.core

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.health.HealthService
import com.myvu.client.hud.ContextualHudWorker
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.MyvuService
import com.myvu.client.service.ServiceWatchdogReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Universal helper to execute a total disconnection and completely inactivate
 * all background services, radios, and sensors across all devices.
 */
object TotalDisconnectHelper {

    fun performTotalDisconnect(
        context: Context,
        showToast: Boolean = true,
        onComplete: (() -> Unit)? = null
    ) {
        LogBus.log("TotalDisconnectHelper: INITIATING TOTAL DISCONNECT FOR ALL DEVICES & SERVICES")

        // 1. Disable auto-reconnect permanently until user explicitly requests connection again
        Prefs.setAutoReconnectEnabled(context, false)

        // 2. Cancel watchdog alarm, HUD worker and any keep-alive mechanisms
        ServiceWatchdogReceiver.cancelWatchdog(context)
        ContextualHudWorker.cancel(context)

        // 3. Immediately release any Bluetooth SCO audio channels and idle TTS engine
        TouchGestureManager.releaseBluetoothSco(context)
        TextToSpeechHelper.shutdown()

        // 4. Inactivate hardware sensors (step counter / detector) without allocating if unused
        try {
            HealthService.syncWithConnectedDevices(context, hasConnectedDevice = false)
        } catch (e: Exception) {
            LogBus.warn("TotalDisconnectHelper: Error unregistering health sensor: ${e.message}")
        }

        // 5. Inactivate all device connections in Room DB & stop active scans
        val bdm = BluetoothDeviceManager.getInstance(context)
        bdm.stopScanning()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                bdm.markAllDevicesDisconnected()
            } catch (e: Exception) {
                LogBus.warn("TotalDisconnectHelper: Error marking devices disconnected: ${e.message}")
            }
        }

        // 6. Stop MyvuService without cold-instantiating it when it is not running
        try {
            if (MyvuService.activeConnection() != null) {
                val stopIntent = Intent(context, MyvuService::class.java).setAction(MyvuService.ACTION_STOP)
                context.startService(stopIntent)
            } else {
                context.stopService(Intent(context, MyvuService::class.java))
            }
        } catch (e: Exception) {
            LogBus.error("TotalDisconnectHelper: Error stopping MyvuService", e)
        }

        if (showToast) {
            Toast.makeText(
                context,
                "Desconexión total realizada. Todos los servicios han sido inactivados.",
                Toast.LENGTH_LONG
            ).show()
        }

        onComplete?.invoke()
    }
}
