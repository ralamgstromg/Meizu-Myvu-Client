package com.myvu.client.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.view.KeyEvent
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.Prefs
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.HeadphoneGestureManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiAudioRouterTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        Prefs.setGeminiForceScoEnabled(context, true)
        Prefs.setGeminiKeepLiveAudioOnScreenOff(context, true)
        Prefs.setGeminiLiveScoTimeoutMinutes(context, 15)
        GeminiAudioRouter.resetForTesting()
        AutoSendAccessibilityService.isGeminiLiveActive = false
        AutoSendAccessibilityService.isGeminiVoiceActive = false
        AutoSendAccessibilityService.isAutoSendActive = false
        AutoSendAccessibilityService.isAutoCallActive = false
        AutoSendAccessibilityService.targetPackage = null
    }

    @After
    fun tearDown() {
        GeminiAudioRouter.resetForTesting()
        AutoSendAccessibilityService.isGeminiLiveActive = false
        AutoSendAccessibilityService.isGeminiVoiceActive = false
        AutoSendAccessibilityService.targetPackage = null
    }

    @Test
    fun selectPreferredBluetoothCandidatePrioritizesMacThenNameThenCommType() {
        val devices = listOf(
            GeminiAudioRouter.BtCommDeviceCandidate(0, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, null, "Earpiece"),
            GeminiAudioRouter.BtCommDeviceCandidate(1, 23, "11:22:33:44:55:01", "Hearing Aid"),
            GeminiAudioRouter.BtCommDeviceCandidate(2, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "11:22:33:44:55:02", "MYVU AR"),
            GeminiAudioRouter.BtCommDeviceCandidate(3, 26, "11:22:33:44:55:03", "Galaxy Buds3 Pro")
        )

        // Exact MAC match (case-insensitive)
        assertEquals(
            3,
            GeminiAudioRouter.selectPreferredBluetoothCandidate(
                devices,
                preferredMac = "11:22:33:44:55:03",
                preferredName = "MYVU AR"
            )
        )

        // Name fallback when MAC missing
        assertEquals(
            2,
            GeminiAudioRouter.selectPreferredBluetoothCandidate(
                devices,
                preferredMac = "FF:FF:FF:FF:FF:FF",
                preferredName = "MYVU"
            )
        )

        // SCO / BLE Headset prioritized over Hearing Aid when no preference matches
        assertEquals(
            2,
            GeminiAudioRouter.selectPreferredBluetoothCandidate(
                devices,
                preferredMac = null,
                preferredName = null
            )
        )

        // Returns null when no Bluetooth communication devices exist
        val nonBtOnly = listOf(
            GeminiAudioRouter.BtCommDeviceCandidate(0, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, null, "Speaker"),
            GeminiAudioRouter.BtCommDeviceCandidate(1, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "11:22:33:44:55:04", "A2DP Sink")
        )
        assertNull(GeminiAudioRouter.selectPreferredBluetoothCandidate(nonBtOnly))
    }

    @Test
    fun shouldPreserveAudioOnScreenOffRespectsModeWindowAndPrefs() {
        var now = 1_000_000L
        GeminiAudioRouter.resetForTesting { now }

        assertFalse(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        // VOICE_TURN preserves audio inside initial 12s window and after mic extension, then expires
        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.VOICE_TURN)
        assertTrue(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        now += 10_000L
        assertTrue(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        GeminiAudioRouter.notifyVoiceMicActivated(context)
        now += 5_000L
        assertTrue(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        now += 5_000L
        assertFalse(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        // LIVE_CONTINUOUS preserves audio on screen-off iff preference is enabled
        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.LIVE_CONTINUOUS)
        assertTrue(GeminiAudioRouter.isLiveSessionActive())
        assertTrue(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))

        Prefs.setGeminiKeepLiveAudioOnScreenOff(context, false)
        assertFalse(GeminiAudioRouter.shouldPreserveAudioOnScreenOff(context))
    }

    @Test
    fun startIdleAndStopSessionResetStateAndUiObservation() {
        var readyCalls = 0
        AutoSendAccessibilityService.geminiLiveUiObserved = true
        AutoSendAccessibilityService.geminiLiveOpenedAtMs = 12345L

        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.LIVE_CONTINUOUS) {
            readyCalls++
        }
        assertEquals(1, readyCalls)
        assertEquals(GeminiAudioSessionMode.LIVE_CONTINUOUS, GeminiAudioRouter.currentMode())
        assertTrue(GeminiAudioRouter.isSessionActive())

        GeminiAudioRouter.stopSession(context, "test_stop")
        assertEquals(GeminiAudioSessionMode.IDLE, GeminiAudioRouter.currentMode())
        assertFalse(GeminiAudioRouter.isSessionActive())
        assertFalse(AutoSendAccessibilityService.geminiLiveUiObserved)
        assertEquals(0L, AutoSendAccessibilityService.geminiLiveOpenedAtMs)

        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.IDLE) {
            readyCalls++
        }
        assertEquals(2, readyCalls)
        assertEquals(GeminiAudioSessionMode.IDLE, GeminiAudioRouter.currentMode())
    }

    @Test
    fun touchGestureManagerLaunchesVoiceAndLiveAndTogglesLiveOff() {
        // Single-turn voice launch
        TouchGestureManager.launchGeminiAssistant(context, isLive = false)
        assertEquals(GeminiAudioSessionMode.VOICE_TURN, GeminiAudioRouter.currentMode())
        assertTrue(AutoSendAccessibilityService.isGeminiVoiceActive)
        assertFalse(AutoSendAccessibilityService.isGeminiLiveActive)

        // Gemini Live launch (verifies regression fix: must NOT bail out before Gemini UI / Live mode)
        TouchGestureManager.launchGeminiAssistant(context, isLive = true)
        assertEquals(GeminiAudioSessionMode.LIVE_CONTINUOUS, GeminiAudioRouter.currentMode())
        assertTrue(GeminiAudioRouter.isLiveSessionActive())
        assertTrue(AutoSendAccessibilityService.isGeminiLiveActive)
        assertFalse(AutoSendAccessibilityService.isGeminiVoiceActive)

        // Repeating Gemini Live while active toggles Bluetooth audio session off
        TouchGestureManager.launchGeminiAssistant(context, isLive = true)
        assertEquals(GeminiAudioSessionMode.IDLE, GeminiAudioRouter.currentMode())
        assertFalse(GeminiAudioRouter.isLiveSessionActive())
    }

    @Test
    fun accessibilityServiceIgnoresLockscreenAndSystemWindowsDuringGeminiLive() {
        val ownPkg = context.packageName
        assertTrue(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit("com.android.systemui", ownPkg))
        assertTrue(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit("android", ownPkg))
        assertTrue(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit(ownPkg, ownPkg))
        assertTrue(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit("com.google.android.inputmethod.latin", ownPkg))

        assertFalse(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit("com.google.android.apps.nexuslauncher", ownPkg))
        assertFalse(AutoSendAccessibilityService.shouldIgnoreWindowForLiveExit("com.whatsapp", ownPkg))
    }

    @Test
    fun lockDevicePreservesActiveLiveAudioWhenEnabled() {
        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.LIVE_CONTINUOUS)
        assertTrue(GeminiAudioRouter.isLiveSessionActive())

        LockScreenHelper.lockDevice(context)
        assertTrue(GeminiAudioRouter.isLiveSessionActive())

        Prefs.setGeminiKeepLiveAudioOnScreenOff(context, false)
        LockScreenHelper.lockDevice(context)
        assertFalse(GeminiAudioRouter.isLiveSessionActive())
        assertEquals(GeminiAudioSessionMode.IDLE, GeminiAudioRouter.currentMode())
    }

    @Test
    fun headsetVoiceAssistButtonTogglesActiveGeminiLiveOff() {
        GeminiAudioRouter.startSession(context, GeminiAudioSessionMode.LIVE_CONTINUOUS)
        assertTrue(GeminiAudioRouter.isLiveSessionActive())

        val manager = HeadphoneGestureManager.getInstance(context)
        val handled = manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.ACTION_DOWN)

        assertTrue(handled)
        assertFalse(GeminiAudioRouter.isLiveSessionActive())
        assertEquals(GeminiAudioSessionMode.IDLE, GeminiAudioRouter.currentMode())
    }
}
