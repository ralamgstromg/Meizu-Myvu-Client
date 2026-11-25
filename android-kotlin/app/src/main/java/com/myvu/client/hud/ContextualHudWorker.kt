package com.myvu.client.hud

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.myvu.client.ai.HudAnswerPager
import com.myvu.client.app.feature.Notifications
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.database.ReminderRepository
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * Evalúa cada hora (trabajo inexacto de WorkManager, sin wakelock propio) si hay algo útil que mostrar en el
 * HUD. Sin gafas conectadas no hace nada: no despierta radio ni red.
 */
class ContextualHudWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!Prefs.proactiveHudEnabled(applicationContext)) return Result.success()
        val conn = MyvuService.activeConnection()
        if (conn == null || conn.state != ConnectionState.READY) return Result.success()

        val now = System.currentTimeMillis()
        val next = ReminderRepository(applicationContext).getPendingReminders()
            .filter { it.triggerAt > now }
            .minByOrNull { it.triggerAt }
        val ctx = HudContext(
            hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            glassesBattery = conn.glassesInfo()?.battery?.takeIf { it > 0 },
            nextReminderTitle = next?.let { it.title.ifBlank { it.body } },
            nextReminderInMin = next?.let { (it.triggerAt - now) / 60_000 }
        )
        val card = engine.evaluate(ctx) ?: return Result.success()
        LogBus.glasses("ContextualHud -> tarjeta '${card.key}'")
        HudAnswerPager.open(card.text)
        conn.sendAction(Notifications.buildShow(card.title, card.text))
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "contextual_hud"
        private val engine = ContextualHudEngine()

        /** Alinea el trabajo periódico con la preferencia. Idempotente; llamar al arrancar y al cambiar el ajuste. */
        fun sync(context: Context) {
            // WorkManager puede no estar inicializado (p. ej. tests JVM): el HUD proactivo es opcional y no
            // debe poder tumbar el arranque de la app.
            try {
                val wm = WorkManager.getInstance(context)
                if (!Prefs.proactiveHudEnabled(context)) {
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
    }
}
