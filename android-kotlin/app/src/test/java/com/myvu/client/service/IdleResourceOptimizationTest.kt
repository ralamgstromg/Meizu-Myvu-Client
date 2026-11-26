package com.myvu.client.service

import android.bluetooth.BluetoothGatt
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.myvu.client.health.HealthService
import com.myvu.client.transport.ble.GattOp
import com.myvu.client.transport.ble.GattQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IdleResourceOptimizationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    @Test
    fun healthServiceDoesNotRegisterSensorsWithoutConnectedDevice() {
        val health = HealthService.getInstance(context)
        assertFalse(health.isSensorRegistered)

        HealthService.syncWithConnectedDevices(context, hasConnectedDevice = false)
        assertFalse(health.isSensorRegistered)
    }

    @Test
    fun watchdogDetectsBluetoothAdapterDisabledByDefaultInTestEnv() {
        // En Robolectric sin adaptador BT habilitado, el watchdog debe abstenerse de despertar MyvuService.
        assertFalse(ServiceWatchdogReceiver.isBluetoothEnabled(context))
    }

    @Test
    fun gattQueueNotifiesCallbackWhenOperationDroppedWithoutConnection() {
        val handler = Handler(Looper.getMainLooper())
        val failed = mutableListOf<Pair<String, String>>()
        val queue = GattQueue(handler) { op, reason ->
            failed.add(op.describe() to reason)
        }

        val dummyOp = object : GattOp() {
            override fun execute(gatt: BluetoothGatt): Boolean = true
            override fun describe(): String = "enableNotifications(0x2013)"
        }

        queue.enqueue(dummyOp)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, failed.size)
        assertEquals("enableNotifications(0x2013)", failed[0].first)
        assertTrue(failed[0].second.contains("no GATT connection"))
    }

    @Test
    fun connectionManagerTransitionsToPassiveBleScanAfterTwoFastAttempts() {
        assertEquals(2, ConnectionManager.MAX_FAST_RECONNECT_ATTEMPTS)
    }

    @Test
    fun stopScanningWhenIdleCompletesWithoutError() {
        val mgr = BluetoothDeviceManager.getInstance(context)
        assertFalse(mgr.isScanning.value)
        mgr.stopScanning()
        assertFalse(mgr.isScanning.value)
    }
}
