package com.myvu.client.hud

/** Foto del contexto del usuario en un instante; la reúne [ContextualHudWorker], el motor solo decide. */
data class HudContext(
    val hourOfDay: Int,
    val glassesBattery: Int?,
    val nextReminderTitle: String?,
    val nextReminderInMin: Long?,
    val overdueRemindersCount: Int = 0,
    val nextMeetingTitle: String? = null,
    val nextMeetingInMin: Long? = null,
    val pendingTasksCount: Int = 0
)

data class HudCard(val key: String, val title: String, val text: String)

/**
 * Reglas para tarjetas proactivas en el HUD. Devuelve a lo sumo una tarjeta por evaluación y se limita
 * a sí mismo (intervalo global + enfriamiento por tipo) para no saturar la pantalla ni gastar batería.
 */
class ContextualHudEngine(
    private val minIntervalMs: Long = 20 * 60 * 1000L,
    private val keyCooldownMs: Long = 3 * 60 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val lastShownByKey = HashMap<String, Long>()
    private var lastShownAny = 0L

    @Synchronized
    fun evaluate(ctx: HudContext): HudCard? {
        val now = clock()
        if (lastShownAny != 0L && now - lastShownAny < minIntervalMs) return null
        val card = candidates(ctx).firstOrNull { c ->
            val last = lastShownByKey[c.key]
            last == null || now - last >= keyCooldownMs
        } ?: return null
        lastShownByKey[card.key] = now
        lastShownAny = now
        return card
    }

    // Orden = prioridad: lo urgente primero.
    private fun candidates(ctx: HudContext): List<HudCard> = buildList {
        val mins = ctx.nextReminderInMin
        if (mins != null && mins in 0..15 && !ctx.nextReminderTitle.isNullOrBlank()) {
            add(HudCard("reminder", "Pronto", "${ctx.nextReminderTitle} · en ${if (mins == 0L) "ahora" else "$mins min"}"))
        }
        val meetingMins = ctx.nextMeetingInMin
        if (meetingMins != null && meetingMins in 0..20 && !ctx.nextMeetingTitle.isNullOrBlank()) {
            val whenLabel = if (meetingMins == 0L) "ahora" else "en $meetingMins min"
            add(HudCard("meeting", "Reunión próxima", "${ctx.nextMeetingTitle} · $whenLabel"))
        }
        val battery = ctx.glassesBattery
        if (battery != null && battery in 1..15) {
            add(HudCard("battery", "Batería de gafas", "Quedan $battery%. Conéctalas al cargador."))
        }
        if (ctx.overdueRemindersCount > 0) {
            val label = if (ctx.overdueRemindersCount == 1) "1 recordatorio vencido" else "${ctx.overdueRemindersCount} recordatorios vencidos"
            add(HudCard("overdue", "Pendiente", "Tienes $label por revisar."))
        }
        if (ctx.hourOfDay in 6..9) {
            val extra = if (ctx.pendingTasksCount > 0) " (${ctx.pendingTasksCount} tareas pendientes)" else ""
            add(HudCard("morning", "Buenos días", "Di “Aura, mi día” para escuchar tu resumen$extra."))
        }
    }
}
