package com.myvu.client.transport.ble

import android.bluetooth.BluetoothGattCharacteristic
import android.os.Handler
import com.myvu.client.core.LogBus

class BleHeartbeat @JvmOverloads constructor(
    private val queue: GattQueue?,
    private val urgentChar: BluetoothGattCharacteristic?,
    scheduler: Scheduler? = null,
    timeProvider: TimeProvider? = null,
    private val isLinkActive: (() -> Boolean)? = null
) {
    interface Scheduler {
        fun postDelayed(runnable: Runnable, delayMs: Long)
        fun removeCallbacks(runnable: Runnable)
    }

    fun interface TimeProvider {
        fun currentTimeMillis(): Long
    }

    private val scheduler: Scheduler = scheduler ?: HandlerScheduler(null)
    private val timeProvider: TimeProvider = timeProvider ?: TimeProvider { System.currentTimeMillis() }

    @JvmOverloads
    constructor(
        queue: GattQueue?,
        urgentChar: BluetoothGattCharacteristic?,
        gatt: Handler,
        isLinkActive: (() -> Boolean)? = null
    ) : this(
        queue,
        urgentChar,
        HandlerScheduler(gatt),
        null,
        isLinkActive
    )

    var isRunning: Boolean = false
        private set
    private var count: Int = 0
    private var lastDataActivityTime: Long = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (isLinkActive != null && !isLinkActive.invoke()) {
                stop()
                return
            }
            if (queue != null && urgentChar != null) {
                queue.enqueue(GattOp.write(urgentChar, HEARTBEAT_DATA))
            }
            count++
            val currentInterval = interval
            if (count == 1) {
                LogBus.log("BLE heartbeat active (every ${currentInterval / 1000}s)")
            }
            this@BleHeartbeat.scheduler.postDelayed(this, currentInterval)
        }
    }

    fun notifyDataActivity() {
        lastDataActivityTime = timeProvider.currentTimeMillis()
        if (isRunning) {
            scheduler.removeCallbacks(tick)
            scheduler.postDelayed(tick, interval)
        }
    }

    val isDataActive: Boolean
        get() = lastDataActivityTime > 0L && (timeProvider.currentTimeMillis() - lastDataActivityTime) < ACTIVE_DATA_TIMEOUT_MS

    val interval: Long
        get() {
            val last = lastDataActivityTime
            val elapsed = if (last > 0L) timeProvider.currentTimeMillis() - last else -1L
            return when {
                isDataActive -> EXTENDED_INTERVAL_MS
                elapsed >= DEEP_IDLE_AFTER_MS -> DEEP_IDLE_INTERVAL_MS
                else -> STANDARD_INTERVAL_MS
            }
        }

    fun start() {
        if (isRunning) return
        isRunning = true
        count = 0
        scheduler.postDelayed(tick, interval)
    }

    fun stop() {
        isRunning = false
        count = 0
        scheduler.removeCallbacks(tick)
    }

    private class HandlerScheduler(private val handler: Handler?) : Scheduler {
        override fun postDelayed(runnable: Runnable, delayMs: Long) {
            handler?.postDelayed(runnable, delayMs)
        }

        override fun removeCallbacks(runnable: Runnable) {
            handler?.removeCallbacks(runnable)
        }
    }

    companion object {
        @JvmField
        val HEARTBEAT_DATA: ByteArray = byteArrayOf(0, 0, 9, 16, 0)
        const val STANDARD_INTERVAL_MS: Long = 20000L
        const val EXTENDED_INTERVAL_MS: Long = 25000L
        const val DEEP_IDLE_INTERVAL_MS: Long = 30000L
        const val DEEP_IDLE_AFTER_MS: Long = 60000L
        const val ACTIVE_DATA_TIMEOUT_MS: Long = 15000L
    }
}
