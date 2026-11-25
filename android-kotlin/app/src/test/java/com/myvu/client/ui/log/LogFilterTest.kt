package com.myvu.client.ui.log

import android.util.Log
import com.myvu.client.core.DeviceSource
import com.myvu.client.core.LogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogFilterTest {
    private var id = 0L
    private fun e(level: Int = Log.INFO, source: DeviceSource = DeviceSource.PHONE, msg: String = "m", tag: String = "myvu", device: String? = null) =
        LogEntry(++id, 1_000L * id, source, level, tag, msg, null, device)

    private val entries = listOf(
        e(Log.ERROR, DeviceSource.GLASSES, "Fallo de enlace BLE"),
        e(Log.WARN, DeviceSource.BLUETOOTH, "Reintentando", device = "Sony WH"),
        e(Log.INFO, DeviceSource.AI, "Respuesta lista", tag = "ai"),
        e(Log.INFO, DeviceSource.PHONE, "Arranque")
    )

    @Test fun presetsSelectByLevelOrSource() {
        assertEquals(1, LogFilter(LogPreset.ERRORS).apply(entries).size)
        assertEquals(1, LogFilter(LogPreset.WARNINGS).apply(entries).size)
        assertEquals(1, LogFilter(LogPreset.GLASSES).apply(entries).size)
        assertEquals(4, LogFilter(LogPreset.ALL).apply(entries).size)
    }

    @Test fun splitSourceAndLevelFiltersCombineIndependently() {
        val filter = LogFilter(sourceFilter = LogSourceFilter.GLASSES, levelFilter = LogLevelFilter.ERROR)
        assertTrue(filter.isActive)
        val filtered = filter.apply(entries)
        assertEquals(1, filtered.size)
        assertEquals(DeviceSource.GLASSES, filtered.first().source)

        assertTrue(LogFilter(sourceFilter = LogSourceFilter.AI, levelFilter = LogLevelFilter.ERROR).apply(entries).isEmpty())
    }

    @Test fun countsBySourceAndLevelReportAccurateTotals() {
        val bySrc = countsBySource(entries)
        assertEquals(4, bySrc[LogSourceFilter.ALL])
        assertEquals(1, bySrc[LogSourceFilter.GLASSES])
        assertEquals(1, bySrc[LogSourceFilter.BLUETOOTH])
        assertEquals(1, bySrc[LogSourceFilter.AI])

        val byLvl = countsByLevel(entries)
        assertEquals(4, byLvl[LogLevelFilter.ALL])
        assertEquals(1, byLvl[LogLevelFilter.ERROR])
        assertEquals(1, byLvl[LogLevelFilter.WARN])
        assertEquals(2, byLvl[LogLevelFilter.INFO])
    }

    @Test fun querySearchesMessageTagAndDeviceCaseInsensitive() {
        assertEquals(1, LogFilter(query = "ble").apply(entries).size)
        assertEquals(1, LogFilter(query = "SONY").apply(entries).size)
        assertEquals(1, LogFilter(query = "ai").apply(entries).count { it.tag == "ai" })
    }

    @Test fun presetAndQueryCombine() {
        assertTrue(LogFilter(LogPreset.AI, "respuesta").apply(entries).size == 1)
        assertTrue(LogFilter(LogPreset.ERRORS, "respuesta").apply(entries).isEmpty())
    }

    @Test fun activeFlagIgnoresBlankQuery() {
        assertFalse(LogFilter(query = "  ").isActive)
        assertTrue(LogFilter(LogPreset.ERRORS).isActive)
    }

    @Test fun countsPerPresetAreReported() {
        val c = countsByPreset(entries)
        assertEquals(4, c[LogPreset.ALL]); assertEquals(1, c[LogPreset.ERRORS]); assertEquals(1, c[LogPreset.AI])
    }

    @Test fun exportListsEventsAndCrashSections() {
        val text = LogExport.build(entries.take(2), now = 0L, crashSections = listOf("crash_log.txt" to "boom"))
        assertTrue(text.contains("Total eventos: 2"))
        assertTrue(text.contains("[GLASSES] [ERROR]"))
        assertTrue(text.contains("(Sony WH)"))
        assertTrue(text.contains("--- crash_log.txt ---\nboom"))
    }
}
