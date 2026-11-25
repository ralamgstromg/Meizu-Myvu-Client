package com.myvu.client.routines

import java.util.Calendar

/** Texto y validación de rutinas, sin depender de la UI (antes vivía en un Fragment). */
object RoutineFormat {

    /** Orden de la semana con letra corta: lunes primero, como en el calendario colombiano. */
    val WEEK: List<Pair<Int, String>> = listOf(
        Calendar.MONDAY to "L", Calendar.TUESDAY to "M", Calendar.WEDNESDAY to "X", Calendar.THURSDAY to "J",
        Calendar.FRIDAY to "V", Calendar.SATURDAY to "S", Calendar.SUNDAY to "D"
    )

    fun describeSchedule(r: ScheduledRoutine): String {
        val period = if (r.hour < 12) "a. m." else "p. m."
        val h12 = when { r.hour == 0 -> 12; r.hour > 12 -> r.hour - 12; else -> r.hour }
        val days = when (r.days) {
            ScheduledRoutine.EVERY_DAY -> "todos los días"
            ScheduledRoutine.WEEKDAYS -> "lunes a viernes"
            else -> WEEK.filter { it.first in r.days }.joinToString(" ") { it.second }
        }
        return "%d:%02d %s · %s".format(h12, r.minute, period, days)
    }

    fun describeContent(r: ScheduledRoutine): String =
        RoutineAction.values().filter { it in r.actions }.joinToString(", ") { it.label } +
            " → " + r.channels.joinToString(", ") { it.label.lowercase() }

    /** Mensaje de error si la rutina no se puede guardar, o null si es válida. */
    fun validate(r: ScheduledRoutine): String? =
        if (r.actions.isEmpty() || r.days.isEmpty()) "Elige al menos un día y una sección." else null
}
