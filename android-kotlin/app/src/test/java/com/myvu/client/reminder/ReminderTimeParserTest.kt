package com.myvu.client.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReminderTimeParserTest {

    @Test
    fun parsesRelativeSpanishAndEnglishTimesWithoutFallback() {
        val now = 1_700_000_000_000L
        val m20 = ReminderTimeParser.parseDetailed("en 20 minutos", now)
        assertFalse(m20.usedFallback)
        assertEquals("relative", m20.sourceKind)
        assertEquals(now + 20 * 60_000L, m20.millis)

        val h2 = ReminderTimeParser.parseDetailed("2h", now)
        assertFalse(h2.usedFallback)
        assertEquals(now + 2 * 3_600_000L, h2.millis)
    }

    @Test
    fun parsesDayKeywordsAnd12HourAmPm() {
        val base = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 25, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val tomorrow = ReminderTimeParser.parseDetailed("mañana a las 3:30 pm", base)
        assertFalse(tomorrow.usedFallback)
        assertEquals("clock", tomorrow.sourceKind)
        val cal = Calendar.getInstance().apply { timeInMillis = tomorrow.millis }
        assertEquals(26, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(15, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))

        val dayAfter = ReminderTimeParser.parseDetailed("pasado mañana 9:00 am", base)
        assertFalse(dayAfter.usedFallback)
        val cal2 = Calendar.getInstance().apply { timeInMillis = dayAfter.millis }
        assertEquals(27, cal2.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, cal2.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun invalidExpressionFlagsFallback() {
        val now = 1_700_000_000_000L
        val parsed = ReminderTimeParser.parseDetailed("cuando pueda", now)
        assertTrue(parsed.usedFallback)
        assertEquals("fallback", parsed.sourceKind)
        assertTrue(parsed.millis > now)
    }
}
