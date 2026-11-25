package com.myvu.client.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.ServiceKeepAliveHelper
import java.util.concurrent.TimeUnit

/**
 * Watchdog periódico respaldado por WorkManager (Android 15/16 compatible) para asegurar que
 * MyvuService siga activo cuando autoReconnectEnabled está encendido y el adaptador BT está activo.
 */
class ServiceWatchdogReceiver : BroadcastReceiver() {

    class WatchdogWorker(
        context: Context,
        params: WorkerParameters
    ) : Worker(context, params) {
        override fun doWork(): Result {
            if (!Prefs.autoReconnectEnabled(applicationContext)) {
                LogBus.trace("WatchdogWorker -> Auto-reconnect disabled; cancelling periodic work")
                cancelWatchdog(applicationContext)
                return Result.success()
            }
            if (!isBluetoothEnabled(applicationContext)) {
                LogBus.trace("WatchdogWorker -> Bluetooth adapter is OFF; skipping service start to save battery")
                return Result.success()
            }
            if (MyvuService.activeConnection() == null) {
                LogBus.log("WatchdogWorker -> Service not running, restarting")
                ServiceKeepAliveHelper.ensureServiceRunning(applicationContext)
            }
            return Result.success()
        }
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        if (!Prefs.autoReconnectEnabled(context)) {
            LogBus.log("ServiceWatchdogReceiver -> Auto-reconnect disabled by user; cancelling watchdog")
            cancelWatchdog(context)
            return
        }
        if (isBluetoothEnabled(context) && MyvuService.activeConnection() == null) {
            LogBus.log("ServiceWatchdogReceiver -> Service not running, restarting")
            ServiceKeepAliveHelper.ensureServiceRunning(context)
        }
        // Migra cualquier alarma heredada a WorkManager periódico.
        scheduleWatchdog(context)
    }

    companion object {
        private const val WATCHDOG_REQUEST_CODE = 9991
        private const val WATCHDOG_WORK_NAME = "myvu_service_watchdog"
        private const val WATCHDOG_INTERVAL_MINUTES = 60L

        internal fun isBluetoothEnabled(context: Context): Boolean {
            return try {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                bm?.adapter?.isEnabled == true
            } catch (_: Exception) {
                false
            }
        }

        @JvmStatic
        fun cancelWatchdog(context: Context) {
            try {
                WorkManager.getInstance(context).cancelUniqueWork(WATCHDOG_WORK_NAME)
            } catch (e: Exception) {
                LogBus.trace("ServiceWatchdog -> WorkManager cancel skipped: ${e.message}")
            }
            try {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val intent = Intent(context, ServiceWatchdogReceiver::class.java)
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    WATCHDOG_REQUEST_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                alarmManager.cancel(pendingIntent)
                LogBus.log("ServiceWatchdog -> Cancelled periodic watchdog")
            } catch (e: Exception) {
                LogBus.warn("ServiceWatchdog -> Failed to cancel legacy alarm: ${e.message}")
            }
        }

        @JvmStatic
        fun scheduleWatchdog(context: Context) {
            if (!Prefs.autoReconnectEnabled(context)) {
                LogBus.log("ServiceWatchdog -> Auto-reconnect disabled; skipping watchdog schedule")
                cancelWatchdog(context)
                return
            }
            try {
                val request = PeriodicWorkRequestBuilder<WatchdogWorker>(
                    WATCHDOG_INTERVAL_MINUTES,
                    TimeUnit.MINUTES
                ).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    WATCHDOG_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
                LogBus.log("ServiceWatchdog -> Scheduled periodic WorkManager watchdog (${WATCHDOG_INTERVAL_MINUTES}m)")
            } catch (e: Exception) {
                LogBus.warn("ServiceWatchdog -> Failed to schedule WorkManager watchdog: ${e.message}")
            }
        }
    }
}
