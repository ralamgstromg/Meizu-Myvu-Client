package com.myvu.client.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ContextualHudEngineTest {
    private var now = 1_000_000L
    private val engine = ContextualHudEngine(clock = { now })
    private fun ctx(battery: Int? = 80, reminder: Long? = null, hour: Int = 14) =
        HudContext(hour, battery, if (reminder != null) "Reunión" else null, reminder)

    @Test fun nothingToShowReturnsNull() = assertNull(engine.evaluate(ctx()))

    @Test fun reminderBeatsLowBattery() {
        assertEquals("reminder", engine.evaluate(ctx(battery = 10, reminder = 5))?.key)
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

    @Test fun morningCardOnlyInMorning() {
        assertNull(engine.evaluate(ctx(hour = 15)))
        assertEquals("morning", engine.evaluate(ctx(hour = 7))?.key)
    }
}
