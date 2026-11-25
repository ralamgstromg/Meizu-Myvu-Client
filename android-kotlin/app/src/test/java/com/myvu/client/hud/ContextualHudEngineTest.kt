package com.myvu.client.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualHudEngineTest {
    private var now = 1_000_000L
    private val engine = ContextualHudEngine(clock = { now })
    private fun ctx(
        battery: Int? = 80,
        reminder: Long? = null,
        hour: Int = 14,
        overdue: Int = 0,
        meetingTitle: String? = null,
        meetingInMin: Long? = null,
        pendingTasks: Int = 0
    ) = HudContext(
        hourOfDay = hour,
        glassesBattery = battery,
        nextReminderTitle = if (reminder != null) "Reunión" else null,
        nextReminderInMin = reminder,
        overdueRemindersCount = overdue,
        nextMeetingTitle = meetingTitle,
        nextMeetingInMin = meetingInMin,
        pendingTasksCount = pendingTasks
    )

    @Test fun nothingToShowReturnsNull() = assertNull(engine.evaluate(ctx()))

    @Test fun reminderBeatsLowBattery() {
        assertEquals("reminder", engine.evaluate(ctx(battery = 10, reminder = 5))?.key)
    }

    @Test fun upcomingMeetingBeatsLowBattery() {
        val card = engine.evaluate(ctx(battery = 10, meetingTitle = "Daily", meetingInMin = 12))
        assertEquals("meeting", card?.key)
        assertTrue(card?.text.orEmpty().contains("Daily"))
    }

    @Test fun overdueRemindersShownWhenNoUrgentMeetingOrLowBattery() {
        val card = engine.evaluate(ctx(overdue = 2))
        assertEquals("overdue", card?.key)
        assertTrue(card?.text.orEmpty().contains("2 recordatorios vencidos"))
    }

    @Test fun lowBatteryShown() = assertEquals("battery", engine.evaluate(ctx(battery = 10))?.key)

    @Test fun globalIntervalThrottles() {
        assertNotNull(engine.evaluate(ctx(battery = 10)))
        now += 60_000
        assertNull(engine.evaluate(ctx(reminder = 3)))
    }

    @Test fun sameKeyHonoursCooldownThenReturns() {
        assertNotNull(engine.evaluate(ctx(battery = 10)))
        now += 30 * 60_000
        assertNull(engine.evaluate(ctx(battery = 10)))
        now += 3 * 60 * 60_000
        assertNotNull(engine.evaluate(ctx(battery = 10)))
    }

    @Test fun morningCardOnlyInMorningAndIncludesTaskCount() {
        assertNull(engine.evaluate(ctx(hour = 15, pendingTasks = 3)))
        val card = engine.evaluate(ctx(hour = 7, pendingTasks = 3))
        assertEquals("morning", card?.key)
        assertTrue(card?.text.orEmpty().contains("3 tareas pendientes"))
    }
}
