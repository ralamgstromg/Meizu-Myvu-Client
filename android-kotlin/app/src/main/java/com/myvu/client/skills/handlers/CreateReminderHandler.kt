package com.myvu.client.skills.handlers

import android.content.Context
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.errors.userMessage
import com.myvu.client.database.ReminderRepository
import com.myvu.client.reminder.ReminderScheduler
import com.myvu.client.reminder.ReminderTimeParser
import com.myvu.client.skills.SkillHandler
import com.myvu.client.skills.SkillResult
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Enhanced Reminder Creation Handler:
 * Parses relative durations ("en 20 minutos", "2h", "3d"), natural dates ("mañana 8:30 am", "pasado mañana 14:00"),
 * ISO date-times, and exact clock times, informing the user explicitly if fallback scheduling was used.
 */
class CreateReminderHandler : SkillHandler {

    override suspend fun execute(context: Context, args: JSONObject): SkillResult {
        return try {
            val title = args.optString("title", "").trim()
            val timeInput = args.optString("time", "").ifBlank {
                args.optString("time_or_minutes", "").ifBlank {
                    args.optString("minutes_from_now", "30")
                }
            }.trim()
            val body = args.optString("body", "").trim()

            if (title.isEmpty()) {
                return SkillResult(false, "Falta especificar el título o motivo del recordatorio.")
            }

            val now = System.currentTimeMillis()
            var usedFallback = false
            val triggerAt: Long = if (timeInput.matches(Regex("^\\d+$")) && timeInput.length <= 5) {
                val mins = timeInput.toLong()
                now + (mins * 60_000L)
            } else {
                val parsed = ReminderTimeParser.parseDetailed(timeInput, now)
                if (parsed.millis > now && !parsed.usedFallback) {
                    parsed.millis
                } else {
                    usedFallback = true
                    now + (30 * 60_000L)
                }
            }

            val repository = ReminderRepository(context)
            val reminder = repository.createReminder(
                title = title,
                body = body,
                triggerAt = triggerAt
            )

            if (reminder != null && reminder.id > 0L) {
                val scheduled = ReminderScheduler.scheduleReminder(
                    context,
                    reminder.id,
                    triggerAt,
                    reminder.alarmRequestCode
                )
                if (!scheduled) {
                    repository.updateReminderState(reminder.id, "FAILED")
                }

                val locale = Prefs.userLocale(context)
                val timeFmt = SimpleDateFormat("h:mm a (EEEE d 'de' MMMM)", locale)
                val formattedTarget = timeFmt.format(Date(triggerAt))
                val fallbackNote = if (usedFallback) {
                    "\n⚠️ *No entendí exactamente \"$timeInput\"; lo dejé en 30 minutos por defecto.*"
                } else {
                    ""
                }

                SkillResult(
                    true,
                    "⏰ **Recordatorio programado**: \"$title\" para el **$formattedTarget**.$fallbackNote",
                    payload = mapOf(
                        "reminderId" to reminder.id,
                        "triggerAt" to triggerAt,
                        "usedFallback" to usedFallback
                    )
                )
            } else {
                SkillResult(false, "No se pudo guardar el recordatorio en la base de datos.")
            }
        } catch (e: Exception) {
            LogBus.error("CreateReminderHandler -> Exception during execution", e)
            SkillResult(false, "Error al programar el recordatorio. ${e.userMessage("CreateReminderHandler")}")
        }
    }
}
