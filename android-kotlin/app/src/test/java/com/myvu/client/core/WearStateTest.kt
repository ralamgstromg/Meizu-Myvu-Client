package com.myvu.client.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WearStateTest {
    @Before
    fun reset() = WearState.resetForTest()

    @Test
    fun updateReportsOnlyRealChanges() {
        assertTrue(WearState.update(5, 0))
        assertFalse(WearState.update(5, 1000))
        assertTrue(WearState.update(0, 2000))
        assertEquals("wear=0", WearState.describe())
    }

    @Test
    fun flappingWarnsOncePerWindow() {
        val before = LogBus.history().count { it.contains("wear sensor is flapping") }
        var t = 0L
        repeat(WearState.FLAP_CHANGES + 4) { i -> WearState.update(if (i % 2 == 0) 5 else 0, t); t += 3000 }
        val warns = LogBus.history().count { it.contains("wear sensor is flapping") } - before
        assertEquals(1, warns)
    }
}
