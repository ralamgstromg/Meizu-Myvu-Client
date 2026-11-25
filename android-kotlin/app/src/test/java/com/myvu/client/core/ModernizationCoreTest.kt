package com.myvu.client.core

import android.bluetooth.le.ScanSettings
import android.content.Context
import com.myvu.client.ai.AiClient
import com.myvu.client.app.CrashReporter
import com.myvu.client.transport.ble.GlassesScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModernizationCoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Prefs.setUserLocaleTag(context, "es-CO")
        Prefs.setUserCurrencyCode(context, "COP")
    }

    @Test
    fun prefsSystemPromptReflectsConfiguredLocaleAndCurrency() {
        Prefs.setUserLocaleTag(context, "en-US")
        Prefs.setUserCurrencyCode(context, "USD")

        val dynamicPrompt = Prefs.systemPrompt(context)
        assertTrue(dynamicPrompt.contains("en-US"))
        assertTrue(dynamicPrompt.contains("USD"))
        assertTrue(AiClient.DEFAULT_SYSTEM_PROMPT.contains("es-CO"))
    }

    @Test
    fun glassesScannerSelectsLowPowerByDefaultAndLowLatencyOnInitialPairing() {
        assertEquals(ScanSettings.SCAN_MODE_LOW_POWER, GlassesScanner.selectScanMode(1, initialPairing = false))
        assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY, GlassesScanner.selectScanMode(1, initialPairing = true))
        assertEquals(ScanSettings.SCAN_MODE_LOW_POWER, GlassesScanner.selectScanMode(2, initialPairing = true))
    }

    @Test
    fun glassesScannerBuildScanFiltersRespectsMacAndStrictUuidMode() {
        val macFilters = GlassesScanner.buildScanFilters("AA:BB:CC:DD:EE:FF", useStrictUuidFilter = false)
        assertNotNull(macFilters)
        assertEquals(1, macFilters!!.size)
        assertEquals("AA:BB:CC:DD:EE:FF", macFilters[0].deviceAddress)

        val uuidFilters = GlassesScanner.buildScanFilters(null, useStrictUuidFilter = true)
        assertNotNull(uuidFilters)
        assertEquals(2, uuidFilters!!.size)

        assertNull(GlassesScanner.buildScanFilters(null, useStrictUuidFilter = false))
    }

    @Test
    fun crashReporterUsesInternalFilesLogsDirectory() {
        val dir = CrashReporter.logDir(context)
        assertEquals(File(context.filesDir, "logs").canonicalPath, dir.canonicalPath)
    }
}
