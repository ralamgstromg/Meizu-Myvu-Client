package com.myvu.client.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogBusPersistenceTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var file: java.io.File

    @Before
    fun setUp() {
        LogBus.isEnabled = true
        LogBus.clear()
        file = tmp.newFile("warn.log")
    }

    @After
    fun tearDown() {
        LogBus.disablePersistence()
        LogBus.clear()
    }

    private fun restart() {
        LogBus.disablePersistence()
        LogBus.clear()
        LogBus.enablePersistence(file)
    }

    @Test
    fun persistsWarnAndErrorOnly_andMarksStart() {
        LogBus.enablePersistence(file)
        LogBus.log("info line")
        LogBus.warn("warn line")
        LogBus.error("error line", IllegalStateException("boom"))
        LogBus.flushPersistence()
        val text = file.readText()
        assertTrue(text.contains("Proceso iniciado"))
        assertTrue(text.contains("warn line"))
        assertTrue(text.contains("error line: IllegalStateException: boom"))
        assertFalse(text.contains("info line"))
    }

    @Test
    fun diagPersistsInfoLine_andSurvivesRestart() {
        LogBus.enablePersistence(file)
        LogBus.diag("battery 55")
        LogBus.log("plain info")
        LogBus.flushPersistence()
        val text = file.readText()
        assertTrue(text.contains("battery 55"))
        assertFalse(text.contains("plain info"))
        restart()
        assertTrue(LogBus.history().any { it.contains("battery 55") })
    }

    @Test
    fun reloadsPreviousProcessLines_afterRestart() {
        LogBus.enablePersistence(file)
        LogBus.warn("BLE link lost\nsecond line")
        LogBus.flushPersistence()
        restart()
        val history = LogBus.history()
        assertTrue(history.any { it.contains("BLE link lost\nsecond line") })
        assertEquals(2, history.count { it.contains("Proceso iniciado") })
    }

    @Test
    fun rotatesWhenFileTooLarge() {
        val line = "1\t5\tPHONE\t" + "x".repeat(600) + "\n"
        file.writeText(line.repeat(600))
        LogBus.enablePersistence(file)
        assertTrue(LogBus.entries().size <= 501)
        LogBus.flushPersistence()
        assertTrue(file.length() < 400 * 1024)
    }

    @Test
    fun clearEmptiesFile() {
        LogBus.enablePersistence(file)
        LogBus.warn("w")
        LogBus.clear()
        LogBus.flushPersistence()
        assertEquals("", file.readText())
    }
}
