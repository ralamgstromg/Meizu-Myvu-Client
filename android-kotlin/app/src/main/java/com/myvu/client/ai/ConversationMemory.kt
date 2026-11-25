package com.myvu.client.ai

/**
 * Memoria multi-turno de la conversación de voz: ventana deslizante acotada por turnos y caracteres,
 * que caduca tras un periodo de inactividad (una pregunta nueva horas después no debe arrastrar contexto).
 * No persiste: es contexto de sesión, el historial permanente vive en UserProfileAnalyzer.
 */
class ConversationMemory(
    private val maxTurns: Int = 6,
    private val maxChars: Int = 1500,
    private val idleExpiryMs: Long = 10 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Turn(val role: String, val text: String)

    private val turns = ArrayDeque<Turn>()
    private var lastActivity = 0L

    @Synchronized
    fun addUser(text: String) = add("Usuario", text)

    @Synchronized
    fun addAssistant(text: String) = add("Asistente", text)

    private fun add(role: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        expireIfIdle()
        turns.addLast(Turn(role, clean.take(MAX_TURN_CHARS)))
        while (turns.size > maxTurns) turns.removeFirst()
        lastActivity = clock()
    }

    @Synchronized
    fun clear() {
        turns.clear()
    }

    /** Bloque de contexto para el prompt, o "" si no hay historial vigente. Conserva los turnos más recientes. */
    @Synchronized
    fun render(): String {
        expireIfIdle()
        if (turns.isEmpty()) return ""
        val kept = ArrayDeque<String>()
        var used = 0
        for (turn in turns.reversed()) {
            val line = "${turn.role}: ${turn.text}"
            if (used + line.length > maxChars && kept.isNotEmpty()) break
            kept.addFirst(line)
            used += line.length
        }
        return "[Conversación reciente]\n" + kept.joinToString("\n") + "\n[Fin conversación reciente]\n"
    }

    private fun expireIfIdle() {
        if (turns.isNotEmpty() && clock() - lastActivity > idleExpiryMs) turns.clear()
    }

    private companion object {
        const val MAX_TURN_CHARS = 600
    }
}
