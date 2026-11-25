package com.myvu.client.ui.log

import android.util.Log
import com.myvu.client.core.DeviceSource
import com.myvu.client.core.LogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Una sola selección de filtro (antes eran chips y píldoras que se pisaban entre sí). */
enum class LogPreset(val label: String) {
    ALL("Todo"), ERRORS("Errores"), WARNINGS("Avisos"),
    GLASSES("Gafas"), BLUETOOTH("Bluetooth"), PHONE("Teléfono"), AI("IA");

    fun matches(e: LogEntry): Boolean = when (this) {
        ALL -> true
        ERRORS -> e.level == Log.ERROR
        WARNINGS -> e.level == Log.WARN
        GLASSES -> e.source == DeviceSource.GLASSES
        BLUETOOTH -> e.source == DeviceSource.BLUETOOTH
        PHONE -> e.source == DeviceSource.PHONE
        AI -> e.source == DeviceSource.AI
    }
}

data class LogFilter(val preset: LogPreset = LogPreset.ALL, val query: String = "") {
    val isActive: Boolean get() = preset != LogPreset.ALL || query.isNotBlank()

    fun matches(e: LogEntry): Boolean {
        if (!preset.matches(e)) return false
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return true
        return e.message.lowercase(Locale.ROOT).contains(q) ||
            e.tag.lowercase(Locale.ROOT).contains(q) ||
            e.deviceName?.lowercase(Locale.ROOT)?.contains(q) == true
    }

    fun apply(entries: List<LogEntry>): List<LogEntry> = entries.filter(::matches)
}

/** Contadores por filtro para las etiquetas de los chips. */
fun countsByPreset(entries: List<LogEntry>): Map<LogPreset, Int> =
    LogPreset.entries.associateWith { p -> entries.count(p::matches) }

/** Texto exportable del registro para soporte. Las trazas de crash se añaden aparte (vienen de archivos). */
object LogExport {
    private fun stamp() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun build(entries: List<LogEntry>, now: Long = System.currentTimeMillis(), crashSections: List<Pair<String, String>> = emptyList()): String {
        val fmt = stamp()
        return buildString {
            append("=== MYVU CLIENT - REGISTRO DE ACTIVIDAD ===\n")
            append("Generado: ").append(fmt.format(Date(now))).append("\n")
            append("Total eventos: ").append(entries.size).append("\n\n")
            for (e in entries) {
                val level = when (e.level) { Log.ERROR -> "ERROR"; Log.WARN -> "WARN "; Log.DEBUG -> "DEBUG"; else -> "INFO " }
                append("[${fmt.format(Date(e.timestamp))}] [${e.source.name}] [$level] [${e.tag}]")
                if (!e.deviceName.isNullOrBlank()) append(" (${e.deviceName})")
                append(": ").append(e.message).append("\n")
                e.throwable?.let { append("   Throwable: ").append(Log.getStackTraceString(it)).append("\n") }
            }
            if (crashSections.isNotEmpty()) {
                append("\n=== CRASH LOGS (más recientes primero) ===\n")
                crashSections.forEach { (name, text) -> append("--- $name ---\n").append(text).append("\n") }
            }
        }
    }
}
