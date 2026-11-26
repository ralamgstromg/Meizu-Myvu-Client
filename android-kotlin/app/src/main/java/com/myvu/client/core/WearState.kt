package com.myvu.client.core

/**
 * Último `wear_status_change` reportado por las gafas. Solo lectura/telemetría: no dispara acciones.
 * El significado de cada código no está confirmado; se registra el valor crudo.
 */
object WearState {
    @Volatile var status: Int = -1
        private set

    private val lock = Any()
    private val changeTimes = ArrayDeque<Long>()
    private var lastFlapWarnAt = 0L

    /**
     * Registra un valor. Devuelve true si cambió respecto al anterior.
     * Si el sensor oscila (>= [FLAP_CHANGES] cambios en [FLAP_WINDOW_MS]) emite un único WARN resumido por
     * [FLAP_WARN_EVERY_MS]; el play/pausa espontáneo de las gafas se correlaciona con esta oscilación.
     */
    fun update(newStatus: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        val changed = newStatus != status
        status = newStatus
        if (changed) recordChange(nowMs)
        return changed
    }

    private fun recordChange(nowMs: Long) {
        val flapping: Boolean
        synchronized(lock) {
            changeTimes.addLast(nowMs)
            while (changeTimes.isNotEmpty() && nowMs - changeTimes.first() > FLAP_WINDOW_MS) changeTimes.removeFirst()
            flapping = changeTimes.size >= FLAP_CHANGES && nowMs - lastFlapWarnAt >= FLAP_WARN_EVERY_MS
            if (flapping) lastFlapWarnAt = nowMs
        }
        if (flapping) {
            LogBus.warn(
                "Glasses wear sensor is flapping: $FLAP_CHANGES+ changes in ${FLAP_WINDOW_MS / 1000}s. " +
                    "With wear detection on, the glasses firmware may pause/resume music by itself."
            )
        }
    }

    fun describe(): String = if (status < 0) "wear=unknown" else "wear=$status"

    internal fun resetForTest() {
        synchronized(lock) { changeTimes.clear(); lastFlapWarnAt = 0L }
        status = -1
    }

    internal const val FLAP_CHANGES = 6
    internal const val FLAP_WINDOW_MS = 60_000L
    private const val FLAP_WARN_EVERY_MS = 300_000L
}
