package com.myvu.client.ui.devices

import android.app.Application
import android.content.Intent
import android.view.KeyEvent
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.database.AppDatabase
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.MediaButtonReceiver
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DevicesViewModelDisconnectTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
        Shadows.shadowOf(app).clearStartedServices()
    }

    @After
    fun tearDown() {
        android.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().clear().apply()
        Shadows.shadowOf(app).clearStartedServices()
    }

    @Test
    fun disconnectGlassesNeverStartsForegroundServiceWithActionStop() = runBlocking {
        val glasses = BluetoothDeviceEntity(
            macAddress = "AA:BB:CC:DD:EE:01",
            name = "MYVU AR",
            deviceType = BluetoothDeviceType.SMART_GLASSES.name,
            isConnected = true
        )
        AppDatabase.getInstance(app).bluetoothDeviceDao().insertOrUpdate(glasses)
        BluetoothDeviceManager.getInstance(app).refreshActiveDevice()
        Prefs.setAutoReconnectEnabled(app, true)

        val vm = DevicesViewModel(app)
        vm.disconnect(glasses)

        assertFalse(Prefs.autoReconnectEnabled(app))
        val started = Shadows.shadowOf(app).nextStartedService
        assertNull(started)
    }

    @Test
    fun myvuServiceActionStopAndMediaButtonReceiverHandleSafely() {
        val stopIntent = Intent(app, MyvuService::class.java).setAction(MyvuService.ACTION_STOP)
        val controller = Robolectric.buildService(MyvuService::class.java, stopIntent).create()
        controller.startCommand(0, 1)

        val receiver = MediaButtonReceiver()
        val mediaIntent = Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(
            Intent.EXTRA_KEY_EVENT,
            KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        )
        receiver.onReceive(app, mediaIntent)
    }
}
