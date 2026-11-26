package com.myvu.client.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.myvu.client.core.LogBus
import com.myvu.client.core.ServiceKeepAliveHelper
import com.myvu.client.database.ReminderRepository

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        val action = intent.action
        LogBus.log("BootReceiver -> Received broadcast action: $action")

        if (Intent.ACTION_BOOT_COMPLETED == action ||
            Intent.ACTION_MY_PACKAGE_REPLACED == action ||
            Intent.ACTION_TIME_CHANGED == action ||
            Intent.ACTION_TIMEZONE_CHANGED == action
        ) {
            val primaryMac = com.myvu.client.core.Prefs.primaryDeviceMac(context).trim()
            val glassesMac = com.myvu.client.core.Prefs.targetMac(context).trim()
            val primaryIsNonGlasses = primaryMac.isNotEmpty() && !primaryMac.equals(glassesMac, ignoreCase = true)
            if (primaryIsNonGlasses) {
                com.myvu.client.service.MyvuService.ensureStartedForHeadphones(context)
                LogBus.log("BootReceiver -> Primary device is non-glasses ($primaryMac); started low-power headphone session on $action")
            } else if (com.myvu.client.core.Prefs.autoReconnectEnabled(context)) {
                try {
                    ServiceKeepAliveHelper.ensureServiceRunning(context)
                    LogBus.log("BootReceiver -> Ensured MyvuService running on $action")
                } catch (e: Exception) {
                    LogBus.error("BootReceiver -> Failed to ensure MyvuService running", e)
                }
            } else {
                LogBus.log("BootReceiver -> Auto-reconnect disabled by user; skipping service start on $action")
            }

            // Proactively check and restore or notify accessibility service status (especially on update)
            if (Intent.ACTION_MY_PACKAGE_REPLACED == action || Intent.ACTION_BOOT_COMPLETED == action) {
                com.myvu.client.service.AutoSendAccessibilityService.checkAndRestoreOrNotify(context)
            }

            if (Intent.ACTION_BOOT_COMPLETED == action ||
                Intent.ACTION_TIME_CHANGED == action ||
                Intent.ACTION_TIMEZONE_CHANGED == action
            ) {
                LogBus.log("BootReceiver -> Rescheduling pending reminders and routines after $action")
                com.myvu.client.routines.RoutineScheduler.scheduleAll(context)

                val repo = ReminderRepository(context)
                val pending = repo.getPendingReminders()

                val now = System.currentTimeMillis()
                for (r in pending) {
                    if (r.triggerAt > now) {
                        ReminderScheduler.scheduleReminder(context, r.id, r.triggerAt, r.alarmRequestCode)
                    } else {
                        repo.updateReminderState(r.id, "FAILED")
                    }
                }
            }
        }
    }
}
