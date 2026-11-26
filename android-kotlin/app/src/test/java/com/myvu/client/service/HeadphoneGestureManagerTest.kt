package com.myvu.client.service

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.database.AppDatabase
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeadphoneGestureManagerTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val dao get() = AppDatabase.getInstance(app).bluetoothDeviceDao()
    private val mgr get() = BluetoothDeviceManager.getInstance(app)
    private val gestureMgr get() = HeadphoneGestureManager.getInstance(app)

    @Before
    fun setUp() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
        runBlocking {
            dao.getAllDevices().forEach { dao.deleteDevice(it.macAddress) }
            mgr.refreshActiveDevice()
        }
    }

    @After
    fun tearDown() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
    }

    @Test
    fun activeHeadphonePrefersConnectedPrimaryGenericOverOtherConnectedHeadphones() = runBlocking {
        val budsMac = "11:11:11:11:11:11"
        val ringMac = "22:22:22:22:22:22"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = budsMac,
                name = "Earbuds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                isPrimary = false
            )
        )
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = ringMac,
                name = "Smart Ring",
                deviceType = BluetoothDeviceType.GENERIC.name,
                isConnected = true,
                isPrimary = true
            )
        )
        mgr.refreshActiveDevice()

        val active = gestureMgr.getActiveHeadphone()
        assertEquals(ringMac, active?.macAddress)
        assertTrue(mgr.isPrimaryDeviceHeadphones())
    }

    @Test
    fun activeHeadphonePrefersConnectedGenericOverDisconnectedHeadphones() = runBlocking {
        val disconnectedHeadphones = "33:33:33:33:33:33"
        val connectedGeneric = "44:44:44:44:44:44"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = disconnectedHeadphones,
                name = "Sony Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = false
            )
        )
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = connectedGeneric,
                name = "BT Controller",
                deviceType = BluetoothDeviceType.GENERIC.name,
                isConnected = true
            )
        )

        val active = gestureMgr.getActiveHeadphone()
        assertEquals(connectedGeneric, active?.macAddress)
    }

    @Test
    fun primaryGlassesReturnFalseForIsPrimaryDeviceHeadphones() = runBlocking {
        val glassesMac = "55:55:55:55:55:55"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = glassesMac,
                name = "MYVU AR",
                deviceType = BluetoothDeviceType.SMART_GLASSES.name,
                isConnected = true,
                isPrimary = true
            )
        )
        mgr.refreshActiveDevice()

        assertFalse(mgr.isPrimaryDeviceHeadphones())
    }

    @Test
    fun executeActionSupportsMirrorAndZenModeCaseInsensitive() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "66:66:66:66:66:66",
                name = "BT Audio",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                ttsEnabled = false
            )
        )
        val mirrorBefore = Prefs.mirrorEnabled(app)
        val zenBefore = Prefs.zenModeEnabled(app)

        gestureMgr.executeAction("toggle_mirror", "test")
        gestureMgr.executeAction("ZEN_MODE", "test")

        assertEquals(!mirrorBefore, Prefs.mirrorEnabled(app))
        assertEquals(!zenBefore, Prefs.zenModeEnabled(app))
    }

    @Test
    fun avrcpNextAndPreviousRouteToConfiguredTap2AndTap3Actions() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "77:77:77:77:77:77",
                name = "TWS Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                tap1Action = "NONE",
                tap2Action = "TOGGLE_MIRROR",
                tap3Action = "ZEN_MODE",
                ttsEnabled = false
            )
        )
        mgr.refreshActiveDevice()

        val mirrorBefore = Prefs.mirrorEnabled(app)
        val zenBefore = Prefs.zenModeEnabled(app)

        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN))
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.ACTION_DOWN))
        delay(200L)

        assertEquals(!mirrorBefore, Prefs.mirrorEnabled(app))
        assertEquals(!zenBefore, Prefs.zenModeEnabled(app))
    }

    @Test
    fun avrcpStepForwardAndBackwardRouteToConfiguredTap2AndTap3Actions() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "78:78:78:78:78:78",
                name = "Step Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                tap1Action = "NONE",
                tap2Action = "TOGGLE_MIRROR",
                tap3Action = "ZEN_MODE",
                ttsEnabled = false
            )
        )
        mgr.refreshActiveDevice()

        val mirrorBefore = Prefs.mirrorEnabled(app)
        val zenBefore = Prefs.zenModeEnabled(app)

        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_STEP_FORWARD, KeyEvent.ACTION_DOWN))
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD, KeyEvent.ACTION_DOWN))
        delay(200L)

        assertEquals(!mirrorBefore, Prefs.mirrorEnabled(app))
        assertEquals(!zenBefore, Prefs.zenModeEnabled(app))
    }

    @Test
    fun tripleTapWithSlowerCadenceOver350msTriggersTap3InsteadOfTap2() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "AA:BB:CC:DD:EE:01",
                name = "realme Buds Clip",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                tap1Action = "NONE",
                tap2Action = "TOGGLE_MIRROR",
                tap3Action = "ZEN_MODE",
                ttsEnabled = false
            )
        )
        mgr.refreshActiveDevice()

        val mirrorBefore = Prefs.mirrorEnabled(app)
        val zenBefore = Prefs.zenModeEnabled(app)

        val looper = shadowOf(Looper.getMainLooper())
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
        looper.idleFor(400L, TimeUnit.MILLISECONDS)
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
        looper.idleFor(400L, TimeUnit.MILLISECONDS)
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN))
        delay(250L)

        // Must execute tap3Action (ZEN_MODE), NOT tap2Action (TOGGLE_MIRROR)
        assertEquals(mirrorBefore, Prefs.mirrorEnabled(app))
        assertEquals(!zenBefore, Prefs.zenModeEnabled(app))
    }

    @Test
    fun doubleTapCommitsAfterDoubleDelayWhenTap3IsNone() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "AA:BB:CC:DD:EE:02",
                name = "DualTap Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                tap1Action = "NONE",
                tap2Action = "TOGGLE_MIRROR",
                tap3Action = "NONE",
                ttsEnabled = false
            )
        )
        mgr.refreshActiveDevice()

        val mirrorBefore = Prefs.mirrorEnabled(app)
        val looper = shadowOf(Looper.getMainLooper())
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN))
        looper.idleFor(150L, TimeUnit.MILLISECONDS)
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN))
        looper.idleFor(400L, TimeUnit.MILLISECONDS)
        delay(200L)

        assertEquals(!mirrorBefore, Prefs.mirrorEnabled(app))
    }

    @Test
    fun mediaPlayAndPauseKeysDispatchSingleTapImmediatelyWhenMultiTapDisabled() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = "88:88:88:88:88:88",
                name = "Mono Headset",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true,
                tap1Action = "TOGGLE_MIRROR",
                tap2Action = "NONE",
                tap3Action = "NONE",
                ttsEnabled = false
            )
        )
        mgr.refreshActiveDevice()

        val initialMirror = Prefs.mirrorEnabled(app)
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.ACTION_DOWN))
        delay(200L)
        assertEquals(!initialMirror, Prefs.mirrorEnabled(app))

        // Advance past TAP_WINDOW_MS (650ms) and ensure KEYCODE_MEDIA_PAUSE also triggers tap1
        shadowOf(Looper.getMainLooper()).idleFor(700L, TimeUnit.MILLISECONDS)
        assertTrue(gestureMgr.onHeadsetButtonEvent(KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.ACTION_DOWN))
        delay(200L)
        assertEquals(initialMirror, Prefs.mirrorEnabled(app))
    }

    @Test
    fun activeHeadphoneSkipsPlaceholderDefaultWhenRealHeadphoneExists() = runBlocking {
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC,
                name = "Auriculares Bluetooth",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isPrimary = true
            )
        )
        val realMac = "99:11:22:33:44:55"
        dao.insertOrUpdate(
            BluetoothDeviceEntity(
                macAddress = realMac,
                name = "Redmi Buds",
                deviceType = BluetoothDeviceType.HEADPHONES.name,
                isConnected = true
            )
        )

        val active = gestureMgr.getActiveHeadphone()
        assertEquals(realMac, active?.macAddress)
    }
}
