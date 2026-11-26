package com.myvu.client.service

import android.os.Looper
import android.view.KeyEvent
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.database.AppDatabase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeadphoneBargeInTest {

    private class FakeSpeech(var speaking: Boolean) : HeadphoneGestureManager.SpeechOutput {
        var stops = 0
        override fun isSpeaking() = speaking
        override fun stop() { stops++; speaking = false }
    }

    @Test
    fun tapWhileSpeakingOnlyStopsSpeech() {
        val manager = HeadphoneGestureManager.getInstance(RuntimeEnvironment.getApplication())
        val original = manager.speech
        val fake = FakeSpeech(speaking = true)
        manager.speech = fake
        try {
            assertTrue(manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
            assertEquals(1, fake.stops)

            // Silent now: the next tap goes through normal tap counting, no extra stop.
            assertTrue(manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
            assertEquals(1, fake.stops)
        } finally {
            manager.speech = original
            shadowOf(Looper.getMainLooper()).idleFor(700L, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun bargeInFollowedByTwoTapsWithinWindowTriggersTap3Action() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val dao = AppDatabase.getInstance(app).bluetoothDeviceDao()
        val btMgr = BluetoothDeviceManager.getInstance(app)
        dao.getAllDevices().forEach { dao.deleteDevice(it.macAddress) }
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "BB:CC:DD:EE:FF:01",
                name = "realme Buds Clip",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                isPrimary = true,
                tap1Action = "NONE",
                tap2Action = "TOGGLE_MIRROR",
                tap3Action = "ZEN_MODE",
                ttsEnabled = false
            )
        )
        btMgr.refreshActiveDevice()

        val manager = HeadphoneGestureManager.getInstance(app)
        val original = manager.speech
        val fake = FakeSpeech(speaking = true)
        manager.speech = fake
        val zenBefore = Prefs.zenModeEnabled(app)
        val mirrorBefore = Prefs.mirrorEnabled(app)

        try {
            val looper = shadowOf(Looper.getMainLooper())
            // Tap 1: interrupts speech
            assertTrue(manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
            assertEquals(1, fake.stops)
            // Tap 2 within window -> tapCount = 2
            looper.idleFor(180L, TimeUnit.MILLISECONDS)
            assertTrue(manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
            // Tap 3 within window -> dispatches tap3Action (ZEN_MODE)
            looper.idleFor(180L, TimeUnit.MILLISECONDS)
            assertTrue(manager.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
            delay(250L)

            assertEquals(mirrorBefore, Prefs.mirrorEnabled(app))
            assertEquals(!zenBefore, Prefs.zenModeEnabled(app))
        } finally {
            manager.speech = original
            dao.getAllDevices().forEach { dao.deleteDevice(it.macAddress) }
        }
    }
}
