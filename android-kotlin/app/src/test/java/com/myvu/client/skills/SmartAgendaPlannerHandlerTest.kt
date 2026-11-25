package com.myvu.client.skills

import com.myvu.client.skills.handlers.SmartAgendaPlannerHandler
import com.myvu.client.skills.handlers.SmartAgendaPlannerHandler.CalendarEvt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class SmartAgendaPlannerHandlerTest {

    private fun calAt(year: Int, month: Int, day: Int, hour: Int, min: Int): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, min, 0)
        }

    @Test
    fun calculatesGenuineFreeSlotsAroundBusyEvents() {
        val base = calAt(2026, 11, 25, 8, 0)
        val (dayStart, dayEnd) = SmartAgendaPlannerHandler.workdayBounds(base)

        val events = listOf(
            CalendarEvt("Standup", calAt(2026, 11, 25, 9, 0).timeInMillis, calAt(2026, 11, 25, 10, 0).timeInMillis),
            CalendarEvt("Almuerzo", calAt(2026, 11, 25, 12, 0).timeInMillis, calAt(2026, 11, 25, 13, 30).timeInMillis)
        )

        val slots = SmartAgendaPlannerHandler.calculateFreeSlots(events, dayStart, dayEnd, minDurationMinutes = 60)
        assertEquals(3, slots.size)
        assertEquals(60, slots[0].durationMinutes)  // 08:00-09:00
        assertEquals(120, slots[1].durationMinutes) // 10:00-12:00
        assertEquals(330, slots[2].durationMinutes) // 13:30-19:00
    }

    @Test
    fun detectsOverlappingMeetingsAsConflicts() {
        val events = listOf(
            CalendarEvt("Sync A", calAt(2026, 11, 25, 10, 0).timeInMillis, calAt(2026, 11, 25, 11, 0).timeInMillis),
            CalendarEvt("Sync B", calAt(2026, 11, 25, 10, 30).timeInMillis, calAt(2026, 11, 25, 11, 30).timeInMillis),
            CalendarEvt("Tarde", calAt(2026, 11, 25, 15, 0).timeInMillis, calAt(2026, 11, 25, 16, 0).timeInMillis)
        )

        val conflicts = SmartAgendaPlannerHandler.detectConflicts(events)
        assertEquals(1, conflicts.size)
        assertEquals("Sync A", conflicts[0].first.title)
        assertEquals("Sync B", conflicts[0].second.title)
    }

    @Test
    fun resolvesTomorrowAndDayAfterTomorrow() {
        val base = calAt(2026, 11, 25, 9, 0)
        val tomorrow = SmartAgendaPlannerHandler.resolveTargetCalendar("mañana", base)
        assertEquals(26, tomorrow.get(Calendar.DAY_OF_MONTH))

        val dayAfter = SmartAgendaPlannerHandler.resolveTargetCalendar("pasado mañana", base)
        assertEquals(27, dayAfter.get(Calendar.DAY_OF_MONTH))
        assertTrue(dayAfter.timeInMillis > tomorrow.timeInMillis)
    }
}
