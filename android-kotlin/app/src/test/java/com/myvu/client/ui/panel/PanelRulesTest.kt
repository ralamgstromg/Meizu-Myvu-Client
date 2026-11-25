package com.myvu.client.ui.panel

import com.myvu.client.service.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelRulesTest {
    @Test fun emptyMacMeansAutoSearch() {
        assertEquals(MacInput.Auto, PanelRules.parseMac("   "))
    }

    @Test fun validMacIsNormalizedToUpperCase() {
        assertEquals(MacInput.Valid("AA:BB:CC:DD:EE:FF"), PanelRules.parseMac(" aa:bb:cc:dd:ee:ff "))
    }

    @Test fun malformedMacIsRejected() {
        assertEquals(MacInput.Invalid, PanelRules.parseMac("AA:BB:CC"))
        assertEquals(MacInput.Invalid, PanelRules.parseMac("GG:BB:CC:DD:EE:FF"))
        assertEquals(MacInput.Invalid, PanelRules.parseMac("AABBCCDDEEFF"))
    }

    @Test fun busyStatesAreTheConnectingOnes() {
        listOf(ConnectionState.BONDING, ConnectionState.CONNECTING, ConnectionState.PAIRING, ConnectionState.SESSION)
            .forEach { assertTrue(it.name, PanelRules.isBusy(it)) }
        listOf(ConnectionState.IDLE, ConnectionState.READY, ConnectionState.FAILED).forEach { assertFalse(it.name, PanelRules.isBusy(it)) }
    }

    @Test fun pairingPhaseFollowsConnectionState() {
        assertEquals(PairingPhase.SEARCHING, PanelRules.phase(ConnectionState.CONNECTING))
        assertEquals(PairingPhase.FOUND, PanelRules.phase(ConnectionState.PAIRING))
        assertEquals(PairingPhase.ALMOST, PanelRules.phase(ConnectionState.SESSION))
        assertEquals(PairingPhase.SUCCESS, PanelRules.phase(ConnectionState.READY))
        assertEquals(PairingPhase.FAILED, PanelRules.phase(ConnectionState.FAILED))
        assertEquals(PairingPhase.IDLE, PanelRules.phase(ConnectionState.IDLE))
    }

    @Test fun batteryLabelHandlesUnknownAndDisconnected() {
        assertEquals("--", PanelRules.batteryLabel(false, 50))
        assertEquals("…", PanelRules.batteryLabel(true, null))
        assertEquals("…", PanelRules.batteryLabel(true, 400))
        assertEquals("73%", PanelRules.batteryLabel(true, 73))
    }

    @Test fun reminderTimeIsRelativeWithinADay() {
        val now = 1_000_000_000L
        assertEquals("Ahora", PanelRules.reminderTime(now - 5, now))
        assertEquals("Vence en 30m", PanelRules.reminderTime(now + 30 * 60_000, now))
        assertEquals("Vence en 2h 5m", PanelRules.reminderTime(now + (2 * 60 + 5) * 60_000L, now))
    }
}
