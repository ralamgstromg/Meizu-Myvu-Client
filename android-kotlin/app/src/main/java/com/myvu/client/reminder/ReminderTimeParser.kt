package com.myvu.client.reminder

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

data class ParsedTime(
    val millis: Long,
    val usedFallback: Boolean,
    val sourceKind: String
)

object ReminderTimeParser {

    private val RELATIVE_PATTERN = Regex(
        "^(?:en|in)?\\s*(\\d+)\\s*(m(?:in(?:uto)?s?)?|h(?:our|ora)?s?|d(?:ia|ay)?s?)$",
        RegexOption.IGNORE_CASE
    )

    private val ISO_DATETIME_PATTERN = Regex(
        "^(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[T\\s]+(\\d{1,2})[:.](\\d{2}))?$"
    )

    private val DAY_CLOCK_PATTERN = Regex(
        "^(?:(pasado\\s+manana|manana|tomorrow|hoy|today)\\s*(?:a\\s+las|at)?\\s*)?(\\d{1,2})(?:[:.](\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?$",
        RegexOption.IGNORE_CASE
    )

    @JvmStatic
    @JvmOverloads
    fun parseDetailed(rawInput: String?, nowMillis: Long = System.currentTimeMillis()): ParsedTime {
        if (rawInput.isNullOrBlank()) {
            return ParsedTime(-1L, usedFallback = false, sourceKind = "empty")
        }

        val cleaned = normalize(rawInput)

        // 1. Epoch millis
        cleaned.toLongOrNull()?.let { millis ->
            if (millis > nowMillis) {
                return ParsedTime(millis, usedFallback = false, sourceKind = "epoch")
            }
        }

        // 2. Relative duration ("en 20 minutos", "2h", "3d", "15m")
        RELATIVE_PATTERN.matchEntire(cleaned)?.let { m ->
            val amount = m.groupValues[1].toIntOrNull()
            val unit = m.groupValues[2].lowercase(Locale.US)
            if (amount != null && amount > 0) {
                val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
                when {
                    unit.startsWith("m") -> cal.add(Calendar.MINUTE, amount)
                    unit.startsWith("h") -> cal.add(Calendar.HOUR_OF_DAY, amount)
                    unit.startsWith("d") -> cal.add(Calendar.DAY_OF_YEAR, amount)
                }
                return ParsedTime(cal.timeInMillis, usedFallback = false, sourceKind = "relative")
            }
        }

        // 3. ISO date or date-time ("2026-12-01 09:30" or "2026-12-01")
        ISO_DATETIME_PATTERN.matchEntire(cleaned)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            val hour = m.groupValues[4].toIntOrNull() ?: 9
            val minute = m.groupValues[5].toIntOrNull() ?: 0
            if (year != null && month in 1..12 && day in 1..31 && hour in 0..23 && minute in 0..59) {
                val cal = Calendar.getInstance().apply {
                    timeInMillis = nowMillis
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month!! - 1)
                    set(Calendar.DAY_OF_MONTH, day!!)
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                return ParsedTime(cal.timeInMillis, usedFallback = false, sourceKind = "iso")
            }
        }

        // 4. Optional day offset ("hoy", "mañana", "pasado mañana") + 12h/24h time
        DAY_CLOCK_PATTERN.matchEntire(cleaned)?.let { m ->
            val dayKeyword = m.groupValues[1]
            val rawHour = m.groupValues[2].toIntOrNull()
            val rawMinStr = m.groupValues[3]
            val rawMin = if (rawMinStr.isEmpty()) 0 else rawMinStr.toIntOrNull()
            val amPm = m.groupValues[4].replace(".", "").lowercase(Locale.US)

            if (rawHour != null && rawMin != null && rawMin in 0..59) {
                val hasExplicitMinOrAmPm = rawMinStr.isNotEmpty() || amPm.isNotEmpty() || dayKeyword.isNotEmpty()
                if (hasExplicitMinOrAmPm) {
                    val hour24 = resolve24Hour(rawHour, amPm)
                    if (hour24 != null) {
                        val cal = Calendar.getInstance().apply {
                            timeInMillis = nowMillis
                            set(Calendar.HOUR_OF_DAY, hour24)
                            set(Calendar.MINUTE, rawMin)
                            set(Calendar.SECOND, 0)
                            set(Calendar.MILLISECOND, 0)
                        }
                        when {
                            dayKeyword.startsWith("pasado") -> cal.add(Calendar.DAY_OF_YEAR, 2)
                            dayKeyword == "manana" || dayKeyword == "tomorrow" -> cal.add(Calendar.DAY_OF_YEAR, 1)
                            dayKeyword == "hoy" || dayKeyword == "today" -> {
                                if (cal.timeInMillis <= nowMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
                            }
                            else -> {
                                if (cal.timeInMillis <= nowMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
                            }
                        }
                        return ParsedTime(cal.timeInMillis, usedFallback = false, sourceKind = "clock")
                    }
                }
            }
        }

        val fallback = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            add(Calendar.MINUTE, 15)
        }
        return ParsedTime(fallback.timeInMillis, usedFallback = true, sourceKind = "fallback")
    }

    @JvmStatic
    fun parseTimeToMillis(rawInput: String?): Long = parseDetailed(rawInput).millis

    private fun resolve24Hour(hour: Int, amPm: String): Int? {
        return when (amPm) {
            "am" -> when (hour) {
                12 -> 0
                in 1..11 -> hour
                else -> null
            }
            "pm" -> when (hour) {
                12 -> 12
                in 1..11 -> hour + 12
                else -> null
            }
            else -> if (hour in 0..23) hour else null
        }
    }

    private fun normalize(raw: String): String {
        return Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.US)
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
