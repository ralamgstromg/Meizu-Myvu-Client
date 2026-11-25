package com.myvu.client.hud

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.myvu.client.ai.HudAnswerPager
import com.myvu.client.app.feature.Notifications
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.database.ReminderRepository
import com.myvu.client.database.TodoRepository
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Evalúa cada hora (trabajo inexacto de WorkManager, sin wakelock propio) si hay algo útil que mostrar en el
 * HUD. Solo se agenda mientras las gafas están conectadas (READY) y se cancela al desconectar para evitar
 * despertares innecesarios sin dispositivos.
 */
class ContextualHudWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!Prefs.proactiveHudEnabled(applicationContext)) return Result.success()
        val conn = MyvuService.activeConnection()
        if (conn == null || conn.state != ConnectionState.READY) return Result.success()

        val now = System.currentTimeMillis()
        val allPendingReminders = ReminderRepository(applicationContext).getPendingReminders()
        val next = allPendingReminders.filter { it.triggerAt > now }.minByOrNull { it.triggerAt }
        val overdueCount = allPendingReminders.count { it.triggerAt in 1 until now }
        val pendingTasksCount = runCatching {
            TodoRepository(applicationContext).getPendingTodos().size
        }.getOrDefault(0)
        val nextMeeting = findNextMeeting(now)

        val ctx = HudContext(
            hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            glassesBattery = conn.glassesInfo()?.battery?.takeIf { it > 0 },
            nextReminderTitle = next?.let { it.title.ifBlank { it.body } },
            nextReminderInMin = next?.let { (it.triggerAt - now) / 60_000 },
            overdueRemindersCount = overdueCount,
            nextMeetingTitle = nextMeeting?.first,
            nextMeetingInMin = nextMeeting?.second,
            pendingTasksCount = pendingTasksCount
        )
        val card = engine.evaluate(ctx) ?: return Result.success()
        LogBus.glasses("ContextualHud -> tarjeta '${card.key}'")
        HudAnswerPager.open(card.text)
        conn.sendAction(Notifications.buildShow(card.title, card.text))
        return Result.success()
    }

    private fun findNextMeeting(now: Long): Pair<String, Long>? {
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.READ_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val upperBound = now + TimeUnit.MINUTES.toMillis(30)
        val projection = arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART)
        val selection = "(${CalendarContract.Events.DTSTART} >= ?) AND (${CalendarContract.Events.DTSTART} <= ?)"
        val args = arrayOf(now.toString(), upperBound.toString())
        return try {
            applicationContext.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                args,
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val title = c.getString(0)?.trim().takeUnless { it.isNullOrBlank() } ?: "Reunión"
                    val start = c.getLong(1)
                    title to ((start - now) / 60_000L).coerceAtLeast(0L)
                } else null
            }
        } catch (e: Exception) {
            LogBus.trace("ContextualHud -> calendar read skipped: ${e.message}")
            null
        }
    }

    companion object {
        private const val WORK_NAME = "contextual_hud"
        private val engine = ContextualHudEngine()

        fun sync(context: Context) {
            try {
                val wm = WorkManager.getInstance(context)
                val conn = MyvuService.activeConnection()
                val glassesReady = conn != null && conn.state == ConnectionState.READY
                if (!Prefs.proactiveHudEnabled(context) || !glassesReady) {
                    wm.cancelUniqueWork(WORK_NAME)
                    return
                }
                val request = PeriodicWorkRequestBuilder<ContextualHudWorker>(1, TimeUnit.HOURS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .build()
                wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
            } catch (e: IllegalStateException) {
                LogBus.warn("ContextualHud -> WorkManager no disponible: ${e.message}")
            }
        }

        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
            } catch (e: IllegalStateException) {
                LogBus.trace("ContextualHud -> WorkManager cancel skipped: ${e.message}")
            }
        }
    }
}
