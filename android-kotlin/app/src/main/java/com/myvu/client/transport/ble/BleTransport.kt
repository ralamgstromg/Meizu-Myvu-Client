package com.myvu.client.transport.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.myvu.client.core.LogBus
import com.myvu.client.transport.Transport
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID

@android.annotation.SuppressLint("MissingPermission")
open class BleTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val conn: Handler,
    private val listener: Listener?
) : Transport {

    interface Listener {
        fun onReady(transport: BleTransport)
        fun onInternalMessage(pkgType: Int, payload: ByteArray)
        fun onExternalMessage(pkgType: Int, payload: ByteArray)
        fun onDisconnected(reason: String)
    }

    private val gattThread: HandlerThread = HandlerThread("myvu-gatt").apply { start() }
    private val gattHandler: Handler = Handler(gattThread.looper)
    private val queue: GattQueue = GattQueue(gattHandler) { op, reason ->
        handleGattOpFailed(op, reason)
    }

    private var gatt: BluetoothGatt? = null
    private var internalChar: BluetoothGattCharacteristic? = null
    private var externalChar: BluetoothGattCharacteristic? = null
    private var urgentChar: BluetoothGattCharacteristic? = null

    private var internalChannel: BleMessageChannel? = null
    private var externalChannel: BleMessageChannel? = null
    private var heartbeat: BleHeartbeat? = null

    @Volatile
    private var _isConnected: Boolean = false
    override val isConnected: Boolean get() = _isConnected

    @Volatile
    var isReady: Boolean = false
        private set

    override val name: String get() = "BLE"

    private val _payloadFlow = MutableSharedFlow<ByteArray>()
    override val payloadFlow: SharedFlow<ByteArray> = _payloadFlow.asSharedFlow()

    @Volatile
    private var disconnectReported: Boolean = false
    private var mtu: Int = DEFAULT_MTU
    private var pendingSubscriptions: Int = 0
    private var connectAttempts: Int = 0
    private var consecutiveWriteFailures: Int = 0
    private var lastRequestedPriority: Int = -1

    fun internal(): BleMessageChannel? = internalChannel
    fun external(): BleMessageChannel? = externalChannel
    fun hasUrgentCharacteristic(): Boolean = urgentChar != null

    /**
     * Solicita ajuste de prioridad de conexión BLE (LOW_POWER en reposo, BALANCED/HIGH en ráfagas/audio)
     * para reducir consumo de batería sin sacrificar latencia cuando hace falta.
     */
    fun requestConnectionPriority(priority: Int): Boolean {
        val g = gatt ?: return false
        if (!_isConnected) return false
        if (lastRequestedPriority == priority) return true
        if (Looper.myLooper() == gattHandler.looper) {
            return try {
                val ok = g.requestConnectionPriority(priority)
                if (ok) lastRequestedPriority = priority
                ok
            } catch (e: SecurityException) {
                LogBus.warn("BLE requestConnectionPriority permission missing: ${e.message}")
                false
            }
        }
        gattHandler.post {
            try {
                if (_isConnected && gatt?.requestConnectionPriority(priority) == true) {
                    lastRequestedPriority = priority
                }
            } catch (e: SecurityException) {
                LogBus.warn("BLE requestConnectionPriority permission missing: ${e.message}")
            }
        }
        return true
    }

    override fun connect() {
        LogBus.log("BLE connecting to ${device.address}...")
        openGatt()
    }

    private fun openGatt() {
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        if (g == null) {
            fail("connectGatt returned null")
            return
        }
        gatt = g
        queue.attach(g)
    }

    private fun retryTransientFailure(status: Int): Boolean {
        if (isReady || disconnectReported) return false
        val maxAttempts = maxAttemptsForDisconnectStatus(status)
        if (maxAttempts <= 0 || connectAttempts >= maxAttempts) {
            return false
        }
        connectAttempts++
        LogBus.warn("BLE connect failed with status=$status -- retrying ($connectAttempts/$maxAttempts)")
        queue.clear()
        gatt?.close()
        gatt = null
        lastRequestedPriority = -1
        gattHandler.postDelayed({
            if (!disconnectReported) openGatt()
        }, RETRY_DELAY_MS)
        return true
    }

    override fun close() {
        // Evitar que disconnect() asíncrono emita un falso onDisconnected después de un cierre intencional.
        disconnectReported = true
        heartbeat?.stop()
        heartbeat = null
        internalChannel?.shutdown()
        externalChannel?.shutdown()
        _isConnected = false
        isReady = false
        lastRequestedPriority = -1
        queue.clear()
        gattHandler.post {
            gatt?.disconnect()
            gatt?.close()
            gatt = null
            gattThread.quitSafely()
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            gattHandler.post {
                if (disconnectReported) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    _isConnected = true
                    consecutiveWriteFailures = 0
                    lastRequestedPriority = -1
                    LogBus.log("BLE connected -- requesting MTU $PREFERRED_MTU")
                    queue.enqueue(GattOp.requestMtu(PREFERRED_MTU))
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    _isConnected = false
                    isReady = false
                    lastRequestedPriority = -1
                    if (retryTransientFailure(status)) return@post
                    fail(describeDisconnect(status))
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            gattHandler.post {
                if (disconnectReported) return@post
                val first = (mtu == DEFAULT_MTU)
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    mtu = newMtu
                    LogBus.log("BLE MTU = $mtu (DMTU ${dmtu()})")
                    applyDmtu()
                } else {
                    LogBus.warn("MTU request failed (status=$status); staying at $mtu")
                }
                queue.complete(BluetoothGatt.GATT_SUCCESS)
                if (first) {
                    gattHandler.postDelayed({
                        if (!disconnectReported && _isConnected) {
                            queue.enqueue(GattOp.discoverServices())
                        }
                    }, DISCOVER_DELAY_MS)
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            gattHandler.post {
                queue.complete(status)
                if (disconnectReported) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("service discovery failed (status=$status)")
                    return@post
                }
                selectChannels()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            gattHandler.post {
                queue.complete(status)
                if (disconnectReported || status != BluetoothGatt.GATT_SUCCESS) return@post
                pendingSubscriptions--
                if (pendingSubscriptions == 0) onSubscriptionsComplete()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            gattHandler.post {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    consecutiveWriteFailures = 0
                }
                queue.complete(status)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            dispatchNotification(c.uuid, value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                dispatchNotification(c.uuid, c.value)
            }
        }
    }

    private fun handleGattOpFailed(op: GattOp, reason: String) {
        if (disconnectReported) return
        val desc = op.describe()
        if (desc.startsWith("enableNotifications")) {
            fail("GATT subscription failed ($desc: $reason)")
            return
        }
        if (desc.startsWith("discoverServices")) {
            fail("service discovery failed ($reason)")
            return
        }
        if (desc.startsWith("write(")) {
            consecutiveWriteFailures++
            if (_isConnected && consecutiveWriteFailures >= MAX_CONSECUTIVE_WRITE_FAILURES) {
                fail("BLE link unresponsive ($consecutiveWriteFailures consecutive GATT write failures: $reason)")
            }
        }
    }

    private fun dispatchNotification(uuid: UUID, value: ByteArray?) {
        if (value == null || value.isEmpty()) return
        val copy = value.clone()
        consecutiveWriteFailures = 0
        heartbeat?.notifyDataActivity()
        conn.post {
            _payloadFlow.tryEmit(copy)
            val ic = internalChar
            val ec = externalChar
            if (ic != null && uuid == ic.uuid) {
                internalChannel?.feed(copy)
            } else if (ec != null && uuid == ec.uuid) {
                externalChannel?.feed(copy)
            } else {
                LogBus.trace("notification on unexpected char $uuid")
            }
        }
    }

    private fun selectChannels() {
        val g = gatt ?: run {
            fail("GATT instance is null during channel selection")
            return
        }
        val present = mutableListOf<String>()
        for (s in g.services) {
            for (c in s.characteristics) {
                present.add(c.uuid.toString().lowercase())
            }
        }

        for (set in Uuids.CHANNEL_SETS) {
            val inChar = findCharacteristic(set[0])
            val exChar = findCharacteristic(set[1])
            if (inChar == null || exChar == null) continue

            internalChar = inChar
            externalChar = exChar
            urgentChar = findCharacteristic(set[2])
            LogBus.log(
                "BLE channels: internal=${GattOp.shortUuid(set[0])} external=${GattOp.shortUuid(set[1])}" +
                        if (urgentChar != null) " urgent=${GattOp.shortUuid(set[2])}" else " urgent=ABSENT"
            )
            subscribe()
            return
        }

        fail("no known StarryNet channel pair on this device; characteristics=$present")
    }

    private fun findCharacteristic(uuid: UUID): BluetoothGattCharacteristic? {
        val g = gatt ?: return null
        for (s in g.services) {
            val c = s.getCharacteristic(uuid)
            if (c != null) return c
        }
        return null
    }

    private fun subscribe() {
        val ic = internalChar
        val ec = externalChar
        if (ic == null || ec == null) return

        internalChannel = BleMessageChannel("internal", writerFor(ic), conn) { pkgType, payload ->
            try {
                listener?.onInternalMessage(pkgType, payload)
            } catch (t: Throwable) {
                LogBus.error("BleTransport: Exception in onInternalMessage listener", t)
            }
        }
        externalChannel = BleMessageChannel("external", writerFor(ec), conn) { pkgType, payload ->
            try {
                listener?.onExternalMessage(pkgType, payload)
            } catch (t: Throwable) {
                LogBus.error("BleTransport: Exception in onExternalMessage listener", t)
            }
        }
        applyDmtu()

        pendingSubscriptions = 2
        queue.enqueue(GattOp.enableNotifications(ic))
        queue.enqueue(GattOp.enableNotifications(ec))
    }

    private fun onSubscriptionsComplete() {
        LogBus.log("BLE subscribed to both channels")
        val uc = urgentChar
        if (uc != null) {
            heartbeat = BleHeartbeat(queue, uc, gattHandler) { _isConnected && !disconnectReported }
            heartbeat?.start()
        } else {
            LogBus.warn("urgent characteristic (0x2022) absent -- no heartbeat, so the glasses' watchdog may drop the link")
        }

        conn.postDelayed({
            if (!_isConnected || disconnectReported) return@postDelayed
            isReady = true
            try {
                listener?.onReady(this)
            } catch (t: Throwable) {
                LogBus.error("BleTransport: Exception in onReady listener", t)
            }
        }, LIVENESS_CHECK_MS)
    }

    private fun writerFor(ch: BluetoothGattCharacteristic): BleMessageChannel.Writer {
        return BleMessageChannel.Writer { packet ->
            heartbeat?.notifyDataActivity()
            queue.enqueue(GattOp.write(ch, packet))
        }
    }

    private fun dmtu(): Int = Math.max(BleMessageChannel.MIN_DMTU, mtu - 5)

    private fun applyDmtu() {
        val d = dmtu()
        internalChannel?.setDmtu(d)
        externalChannel?.setDmtu(d)
    }

    private fun fail(reason: String) {
        if (disconnectReported) return
        disconnectReported = true
        heartbeat?.stop()
        _isConnected = false
        isReady = false
        lastRequestedPriority = -1
        conn.post {
            try {
                listener?.onDisconnected(reason)
            } catch (t: Throwable) {
                LogBus.error("BleTransport: Exception in onDisconnected listener", t)
            }
        }
    }

    override fun send(payload: ByteArray) {
        externalChannel?.send(payload, BlePackets.PKG_COMMON_DATA)
    }

    companion object {
        private const val DEFAULT_MTU = 23
        private const val PREFERRED_MTU = 517
        private const val DISCOVER_DELAY_MS = 600L
        private const val LIVENESS_CHECK_MS = 1500L
        internal const val GATT_ERROR_133 = 133
        internal const val GATT_TIMEOUT_147 = 147
        internal const val MAX_CONNECT_ATTEMPTS = 3
        internal const val MAX_TIMEOUT_147_ATTEMPTS = 1
        private const val RETRY_DELAY_MS = 1000L
        private const val MAX_CONSECUTIVE_WRITE_FAILURES = 4

        internal fun maxAttemptsForDisconnectStatus(status: Int): Int = when (status) {
            GATT_TIMEOUT_147 -> MAX_TIMEOUT_147_ATTEMPTS
            GATT_ERROR_133 -> MAX_CONNECT_ATTEMPTS
            else -> 0
        }

        private fun describeDisconnect(status: Int): String {
            return when (status) {
                8 -> "link supervision timeout (glasses went out of range or powered off)"
                19 -> "glasses closed the BLE link. They most likely only accept their currently-bonded phone -- disconnect the glasses in the MYVU app and retry"
                22 -> "link terminated by the local host"
                133 -> "GATT_ERROR (133) -- generic connect failure; usually means the device is not advertising or is already connected elsewhere"
                147 -> "GATT_CONNECTION_TIMEOUT (147) -- 30s timeout; glasses are off, out of range, or not in BLE advertising mode"
                BluetoothGatt.GATT_SUCCESS -> "disconnected"
                else -> "disconnected (status=$status)"
            }
        }
    }
}
