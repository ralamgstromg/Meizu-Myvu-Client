package com.myvu.client.skills.handlers

import android.content.ContentResolver
import android.content.Context
import android.provider.CalendarContract
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.errors.userMessage
import com.myvu.client.skills.SkillHandler
import com.myvu.client.skills.SkillResult
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Native Smart Agenda Planner Handler:
 * Scans local Android CalendarProvider, detects real meeting overlap conflicts,
 * and computes genuine open schedule slots across the workday.
 */
class SmartAgendaPlannerHandler : SkillHandler {

    data class CalendarEvt(
        val title: String,
        val startMillis: Long,
        val endMillis: Long
    )

    data class FreeSlot(
        val startMillis: Long,
        val endMillis: Long
    ) {
        val durationMinutes: Int get() = ((endMillis - startMillis) / 60_000L).toInt()
    }

    override suspend fun execute(context: Context, args: JSONObject): SkillResult {
        return try {
            val targetDateStr = args.optString("target_date", "hoy").trim()
            val durationMins = args.optInt("duration_minutes", 30).coerceIn(10, 480)

            val calendar = resolveTargetCalendar(targetDateStr)
            val locale = Prefs.userLocale(context)
            val dateFormat = SimpleDateFormat("EEEE, d 'de' MMMM 'de' yyyy", locale)
            val timeFormat = SimpleDateFormat("h:mm a", locale)
            val formattedDate = dateFormat.format(calendar.time)

            val eventsList = fetchCalendarEventsForDay(context, calendar)
            val workWindow = workdayBounds(calendar)
            val freeSlots = calculateFreeSlots(
                events = eventsList,
                dayStartMillis = workWindow.first,
                dayEndMillis = workWindow.second,
                minDurationMinutes = durationMins
            )
            val conflicts = detectConflicts(eventsList)

            val sb = StringBuilder()
            sb.append("📅 **Agenda para $formattedDate**:\n\n")

            if (eventsList.isEmpty()) {
                sb.append("✅ **Día libre**: No hay eventos agendados entre 08:00 y 19:00.\n")
                sb.append("💡 *Ventana recomendada ($durationMins min)*: 09:00 a. m. – 12:00 p. m.")
            } else {
                sb.append("📋 **Compromisos (${eventsList.size})**:\n")
                eventsList.forEach { evt ->
                    sb.append("• `${timeFormat.format(Date(evt.startMillis))} - ${timeFormat.format(Date(evt.endMillis))}`: **${evt.title}**\n")
                }

                if (conflicts.isNotEmpty()) {
                    sb.append("\n⚠️ **Cruces detectados (${conflicts.size})**:\n")
                    conflicts.forEach { (a, b) ->
                        sb.append("• **${a.title}** se cruza con **${b.title}**\n")
                    }
                }

                sb.append("\n💡 **Espacios libres reales (≥ $durationMins min)**:\n")
                if (freeSlots.isEmpty()) {
                    sb.append("• Sin huecos de $durationMins min disponibles entre 08:00 y 19:00.\n")
                } else {
                    freeSlots.take(4).forEach { slot ->
                        sb.append("• `${timeFormat.format(Date(slot.startMillis))} - ${timeFormat.format(Date(slot.endMillis))}` (${slot.durationMinutes} min)\n")
                    }
                }
            }

            SkillResult(
                success = true,
                message = sb.toString().trim(),
                payload = mapOf(
                    "eventCount" to eventsList.size,
                    "freeSlotCount" to freeSlots.size,
                    "conflictCount" to conflicts.size,
                    "date" to formattedDate
                )
            )
        } catch (e: Exception) {
            LogBus.error("SmartAgendaPlannerHandler -> Exception reading calendar", e)
            SkillResult(false, "Error al consultar la agenda del calendario. ${e.userMessage("SmartAgendaPlannerHandler")}")
        }
    }

    private fun fetchCalendarEventsForDay(context: Context, cal: Calendar): List<CalendarEvt> {
        val events = mutableListOf<CalendarEvt>()

        val startOfDay = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val endOfDay = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val projection = arrayOf(
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND
        )

        val selection = "(${CalendarContract.Events.DTSTART} >= ?) AND (${CalendarContract.Events.DTSTART} <= ?)"
        val selectionArgs = arrayOf(startOfDay.toString(), endOfDay.toString())

        try {
            val cr: ContentResolver = context.contentResolver
            cr.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { cursor ->
                val titleIdx = cursor.getColumnIndex(CalendarContract.Events.TITLE)
                val startIdx = cursor.getColumnIndex(CalendarContract.Events.DTSTART)
                val endIdx = cursor.getColumnIndex(CalendarContract.Events.DTEND)

                while (cursor.moveToNext()) {
                    val title = if (titleIdx >= 0) cursor.getString(titleIdx) ?: "Reunión" else "Reunión"
                    val dtStart = if (startIdx >= 0) cursor.getLong(startIdx) else 0L
                    val dtEnd = if (endIdx >= 0) cursor.getLong(endIdx) else dtStart + 1_800_000L
                    if (dtEnd > dtStart) {
                        events.add(CalendarEvt(title, dtStart, dtEnd))
                    }
                }
            }
        } catch (e: Exception) {
            LogBus.error("SmartAgendaPlannerHandler -> Calendar ContentResolver query error", e)
        }

        return events
    }

    companion object {
        private const val WORKDAY_START_HOUR = 8
        private const val WORKDAY_END_HOUR = 19

        internal fun resolveTargetCalendar(
            targetDateStr: String,
            base: Calendar = Calendar.getInstance()
        ): Calendar {
            val cal = base.clone() as Calendar
            val norm = Normalizer.normalize(targetDateStr, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
                .lowercase(Locale.US)
                .trim()

            when {
                norm.contains("pasado manana") -> cal.add(Calendar.DAY_OF_YEAR, 2)
                norm.contains("manana") || norm.contains("tomorrow") -> cal.add(Calendar.DAY_OF_YEAR, 1)
                else -> {
                    val weekdays = mapOf(
                        "lunes" to Calendar.MONDAY, "monday" to Calendar.MONDAY,
                        "martes" to Calendar.TUESDAY, "tuesday" to Calendar.TUESDAY,
                        "miercoles" to Calendar.WEDNESDAY, "wednesday" to Calendar.WEDNESDAY,
                        "jueves" to Calendar.THURSDAY, "thursday" to Calendar.THURSDAY,
                        "viernes" to Calendar.FRIDAY, "friday" to Calendar.FRIDAY,
                        "sabado" to Calendar.SATURDAY, "saturday" to Calendar.SATURDAY,
                        "domingo" to Calendar.SUNDAY, "sunday" to Calendar.SUNDAY
                    )
                    val targetDow = weekdays.entries.firstOrNull { norm.contains(it.key) }?.value
                    if (targetDow != null) {
                        var safety = 0
                        while (cal.get(Calendar.DAY_OF_WEEK) != targetDow && safety < 7) {
                            cal.add(Calendar.DAY_OF_YEAR, 1)
                            safety++
                        }
                    }
                }
            }
            return cal
        }

        internal fun workdayBounds(cal: Calendar): Pair<Long, Long> {
            val start = (cal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, WORKDAY_START_HOUR)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val end = (cal.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, WORKDAY_END_HOUR)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            return start to end
        }

        internal fun calculateFreeSlots(
            events: List<CalendarEvt>,
            dayStartMillis: Long,
            dayEndMillis: Long,
            minDurationMinutes: Int
        ): List<FreeSlot> {
            if (dayEndMillis <= dayStartMillis) return emptyList()
            val minMs = minDurationMinutes * 60_000L
            val clamped = events
                .map { it.startMillis.coerceAtLeast(dayStartMillis) to it.endMillis.coerceAtMost(dayEndMillis) }
                .filter { it.second > it.first }
                .sortedBy { it.first }

            val merged = mutableListOf<Pair<Long, Long>>()
            for (interval in clamped) {
                val last = merged.lastOrNull()
                if (last == null || interval.first > last.second) {
                    merged.add(interval)
                } else {
                    merged[merged.lastIndex] = last.first to maxOf(last.second, interval.second)
                }
            }

            val slots = mutableListOf<FreeSlot>()
            var cursor = dayStartMillis
            for ((busyStart, busyEnd) in merged) {
                if (busyStart - cursor >= minMs) {
                    slots.add(FreeSlot(cursor, busyStart))
                }
                cursor = maxOf(cursor, busyEnd)
            }
            if (dayEndMillis - cursor >= minMs) {
                slots.add(FreeSlot(cursor, dayEndMillis))
            }
            return slots
        }

        internal fun detectConflicts(events: List<CalendarEvt>): List<Pair<CalendarEvt, CalendarEvt>> {
            val sorted = events.sortedBy { it.startMillis }
            val conflicts = mutableListOf<Pair<CalendarEvt, CalendarEvt>>()
            for (i in sorted.indices) {
                for (j in i + 1 until sorted.size) {
                    if (sorted[j].startMillis < sorted[i].endMillis) {
                        conflicts.add(sorted[i] to sorted[j])
                    } else {
                        break
                    }
                }
            }
            return conflicts
        }
    }
}
