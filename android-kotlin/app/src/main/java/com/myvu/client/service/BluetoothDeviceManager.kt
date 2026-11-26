package com.myvu.client.service

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.myvu.client.audio.GeminiAudioRouter
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.database.AppDatabase
import com.myvu.client.health.HealthService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Universal Bluetooth Device Manager.
 * Detects, classifies, registers, and tracks connections for all Bluetooth devices
 * (Smart Glasses, Headphones/Earbuds, and Generic Bluetooth Wearables).
 */
class BluetoothDeviceManager private constructor(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val db = AppDatabase.getInstance(context)
    private val dao = db.bluetoothDeviceDao()

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _discoveredDevices = MutableStateFlow<List<BluetoothDeviceEntity>>(emptyList())
    val discoveredDevices: StateFlow<List<BluetoothDeviceEntity>> = _discoveredDevices.asStateFlow()

    private val _unbondedDiscoveredDevices = MutableStateFlow<List<BluetoothDeviceEntity>>(emptyList())
    val unbondedDiscoveredDevices: StateFlow<List<BluetoothDeviceEntity>> = _unbondedDiscoveredDevices.asStateFlow()

    private val _activeDevice = MutableStateFlow<BluetoothDeviceEntity?>(null)
    val activeDevice: StateFlow<BluetoothDeviceEntity?> = _activeDevice.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    @Volatile
    private var leScanActive: Boolean = false

    @Volatile
    private var anyConnectedCached: Boolean = false

    @Volatile
    private var hasConnectedHeadphonesCached: Boolean = false

    @Volatile
    private var preferredAudioCached: BluetoothDeviceEntity? = null

    @Volatile
    private var activeGlassesCached: BluetoothDeviceEntity? = null

    @Volatile
    private var activeNonGlassesCached: BluetoothDeviceEntity? = null

    @Volatile
    private var a2dpProxy: BluetoothA2dp? = null

    @Volatile
    private var headsetProxy: BluetoothHeadset? = null

    @Volatile
    private var a2dpBindingInFlight: Boolean = false

    @Volatile
    private var headsetBindingInFlight: Boolean = false

    private val audioProfileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = proxy as? BluetoothA2dp
                    a2dpBindingInFlight = false
                }
                BluetoothProfile.HEADSET -> {
                    headsetProxy = proxy as? BluetoothHeadset
                    headsetBindingInFlight = false
                }
            }
            syncPairedDevices()
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> {
                    a2dpProxy = null
                    a2dpBindingInFlight = false
                }
                BluetoothProfile.HEADSET -> {
                    headsetProxy = null
                    headsetBindingInFlight = false
                }
            }
        }
    }

    private fun bindAudioProfileProxies() {
        if (!hasBluetoothPermission()) return
        val adapter = bluetoothAdapter ?: return
        if (a2dpProxy == null && !a2dpBindingInFlight) {
            a2dpBindingInFlight = true
            val ok = runCatching { adapter.getProfileProxy(context, audioProfileListener, BluetoothProfile.A2DP) }.getOrDefault(false)
            if (!ok) a2dpBindingInFlight = false
        }
        if (headsetProxy == null && !headsetBindingInFlight) {
            headsetBindingInFlight = true
            val ok = runCatching { adapter.getProfileProxy(context, audioProfileListener, BluetoothProfile.HEADSET) }.getOrDefault(false)
            if (!ok) headsetBindingInFlight = false
        }
    }

    private fun readConnectedAudioProfileMacs(): Set<String> {
        if (!hasBluetoothPermission()) return emptySet()
        val macs = mutableSetOf<String>()
        runCatching {
            a2dpProxy?.connectedDevices?.forEach { d ->
                d.address?.takeIf { it.isNotBlank() }?.let { macs.add(it.uppercase()) }
            }
        }
        runCatching {
            headsetProxy?.connectedDevices?.forEach { d ->
                d.address?.takeIf { it.isNotBlank() }?.let { macs.add(it.uppercase()) }
            }
        }
        return macs
    }

    private fun isConnectedOnAnyAudioProfile(device: BluetoothDevice): Boolean {
        if (!hasBluetoothPermission()) return false
        val a2dpConnected = runCatching {
            a2dpProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        val hfpConnected = runCatching {
            headsetProxy?.getConnectionState(device) == BluetoothProfile.STATE_CONNECTED
        }.getOrDefault(false)
        return a2dpConnected || hfpConnected
    }

    private val scanHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val scanTimeoutRunnable = Runnable {
        LogBus.log("BluetoothDeviceManager -> Scan timeout reached (10s); stopping discovery")
        stopScanning()
    }

    private var receiverRegistered = false

    private fun safeDeviceName(device: BluetoothDevice): String? {
        if (!hasBluetoothPermission()) return null
        return try {
            device.name
        } catch (_: SecurityException) {
            null
        }
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (btState) {
                    BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                        LogBus.bluetooth("BluetoothDeviceManager -> Bluetooth adapter OFF ($btState)")
                        stopScanning()
                        GeminiAudioRouter.stopSession(this@BluetoothDeviceManager.context, "bluetooth_adapter_off")
                        MyvuService.activeConnection()?.onBluetoothAdapterOff()
                        markAllDevicesDisconnectedAsync()
                    }
                    BluetoothAdapter.STATE_ON -> {
                        LogBus.bluetooth("BluetoothDeviceManager -> Bluetooth adapter ON")
                        bindAudioProfileProxies()
                        syncPairedDevices()
                        MyvuService.activeConnection()?.onBluetoothAdapterOn()
                    }
                }
                return
            }

            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    if (device != null) {
                        LogBus.log("BluetoothDeviceManager -> Device connected: ${safeDeviceName(device) ?: "Unknown"} (${device.address})")
                        val battery = readDeviceBattery(device)
                        handleDeviceConnectionChanged(device, true, battery)
                        MyvuService.activeConnection()?.onDeviceAclConnected(device.address)
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    if (device != null) {
                        val activeConn = MyvuService.activeConnection()
                        val targetMac = Prefs.targetMac(context).trim()
                        val bleReadyForDevice = activeConn?.state == ConnectionState.READY &&
                            targetMac.isNotEmpty() &&
                            device.address.equals(targetMac, ignoreCase = true)
                        if (bleReadyForDevice) {
                            LogBus.trace("BluetoothDeviceManager -> Classic ACL disconnected for ${device.address} while BLE session stays READY")
                        } else {
                            LogBus.log("BluetoothDeviceManager -> Device disconnected: ${safeDeviceName(device) ?: "Unknown"} (${device.address})")
                            handleDeviceConnectionChanged(device, false)
                        }
                    }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    if (device != null) {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                        val activeConn = MyvuService.activeConnection()
                        val targetMac = Prefs.targetMac(context).trim()
                        val bleReadyForDevice = activeConn?.state == ConnectionState.READY &&
                            targetMac.isNotEmpty() &&
                            device.address.equals(targetMac, ignoreCase = true)
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            LogBus.log("BluetoothDeviceManager -> Audio profile connected: ${safeDeviceName(device) ?: device.address} (${device.address})")
                            handleDeviceConnectionChanged(device, true, readDeviceBattery(device))
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED && !bleReadyForDevice && !isConnectedOnAnyAudioProfile(device)) {
                            LogBus.log("BluetoothDeviceManager -> Audio profile disconnected: ${safeDeviceName(device) ?: device.address} (${device.address})")
                            handleDeviceConnectionChanged(device, false)
                        }
                    }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                    val prevBondState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                    if (device != null) {
                        handleBondStateChanged(device, bondState, prevBondState)
                    }
                }
                "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED" -> {
                    val level = intent.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                    if (device != null && level in 0..100) {
                        LogBus.log("BluetoothDeviceManager -> Battery changed for ${safeDeviceName(device) ?: device.address}: $level%")
                        handleDeviceBatteryChanged(device.address, level)
                    }
                }
                "android.bluetooth.headset.action.VENDOR_SPECIFIC_HEADSET_EVENT" -> {
                    val cmd = intent.getStringExtra("android.bluetooth.headset.extra.VENDOR_SPECIFIC_HEADSET_EVENT_CMD")
                    if (cmd == "+IPHONEACCEV" && device != null) {
                        val args = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getSerializableExtra(
                                "android.bluetooth.headset.extra.VENDOR_SPECIFIC_HEADSET_EVENT_ARGS",
                                java.io.Serializable::class.java
                            ) as? Array<*>
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getSerializableExtra("android.bluetooth.headset.extra.VENDOR_SPECIFIC_HEADSET_EVENT_ARGS") as? Array<*>
                        }
                        val level = parseAppleBatteryArgs(args)
                        if (level != null && level in 0..100) {
                            LogBus.log("BluetoothDeviceManager -> Headset battery (+IPHONEACCEV) for ${safeDeviceName(device) ?: device.address}: $level%")
                            handleDeviceBatteryChanged(device.address, level)
                        }
                    }
                }
                BluetoothDevice.ACTION_FOUND -> {
                    if (device != null) {
                        handleDeviceDiscovered(device)
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    scanHandler.removeCallbacks(scanTimeoutRunnable)
                    _isScanning.value = false
                    LogBus.log("BluetoothDeviceManager -> Discovery finished")
                }
            }
        }
    }

    init {
        registerReceiver()
        bindAudioProfileProxies()
        syncPairedDevices()
    }

    private fun hasBluetoothPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED
        }
    }

    /** Discovery needs BLUETOOTH_SCAN on Android 12+; without it startDiscovery() fails silently. */
    private fun hasScanPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
            addAction("android.bluetooth.headset.action.VENDOR_SPECIFIC_HEADSET_EVENT")
        }
        context.registerReceiver(bluetoothReceiver, filter)
        receiverRegistered = true
    }

    /**
     * Classifies a Bluetooth device into SMART_GLASSES, HEADPHONES, or GENERIC.
     */
    fun classifyDevice(name: String?, bluetoothClass: BluetoothClass?, macAddress: String? = null): BluetoothDeviceType {
        val configuredMac = Prefs.targetMac(context).lowercase()
        return classifyDeviceSimple(name, bluetoothClass, configuredMac, macAddress)
    }

    /**
     * Reads system paired devices and saves them into the local database with their classified category.
     * Also detects Bluetooth audio outputs that are already active at startup.
     */
    @SuppressLint("MissingPermission")
    fun syncPairedDevices() {
        if (!hasBluetoothPermission()) {
            LogBus.warn("BluetoothDeviceManager -> Missing BLUETOOTH_CONNECT permission")
            return
        }

        scope.launch {
            try {
                bindAudioProfileProxies()
                val activeAudioTargets = readConnectedAudioOutputIdentifiers()
                val profileConnectedMacs = readConnectedAudioProfileMacs()
                val proxiesBound = a2dpProxy != null || headsetProxy != null
                var connectedAudioOrPeripheralFound = false
                val glassesReady = MyvuService.activeConnection()?.state == ConnectionState.READY
                val configuredTargetMac = Prefs.targetMac(context).trim()
                val bonded = bluetoothAdapter?.bondedDevices ?: emptySet()
                for (bDevice in bonded) {
                    val name = bDevice.name ?: "Dispositivo Bluetooth"
                    val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) bDevice.alias else null
                    val mac = bDevice.address
                    val type = classifyDevice(name, bDevice.bluetoothClass, mac)
                    val battery = readDeviceBattery(bDevice)
                    val audioActive = activeAudioTargets.matches(mac, name, alias) ||
                        mac.uppercase() in profileConnectedMacs

                    val existing = dao.getDevice(mac)
                    val effectiveType = existing?.deviceType?.takeUnless { it == BluetoothDeviceType.GENERIC.name } ?: type.name
                    val isConnectedNow = when {
                        audioActive -> true
                        effectiveType == BluetoothDeviceType.SMART_GLASSES.name && glassesReady ->
                            configuredTargetMac.isBlank() || mac.equals(configuredTargetMac, ignoreCase = true)
                        effectiveType != BluetoothDeviceType.SMART_GLASSES.name && !proxiesBound && existing?.isConnected == true -> true
                        else -> false
                    }

                    if (isConnectedNow && effectiveType != BluetoothDeviceType.SMART_GLASSES.name) {
                        connectedAudioOrPeripheralFound = true
                    }

                    if (existing == null) {
                        val seeded = if (effectiveType == BluetoothDeviceType.SMART_GLASSES.name) {
                            seedGlassesFromPlaceholderOrPrefs(mac, name, isConnectedNow, battery)
                        } else {
                            seedNonGlassesFromDefault(mac, name, effectiveType, isConnectedNow, battery)
                        }
                        dao.insertOrUpdate(seeded)
                    } else {
                        // Preserve user customized gestures and update name/type/battery/connection if needed
                        dao.insertOrUpdate(
                            existing.copy(
                                name = name,
                                deviceType = effectiveType,
                                isConnected = isConnectedNow,
                                batteryLevel = battery ?: existing.batteryLevel
                            )
                        )
                    }
                }
                // Ensure a Primary Device is designated if none is set
                if (dao.getPrimaryDevice() == null) {
                    val primaryMac = Prefs.primaryDeviceMac(context).takeIf { it.isNotBlank() }
                        ?: dao.getAllDevices().find { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }?.macAddress
                        ?: dao.getAllDevices().firstOrNull()?.macAddress
                    if (primaryMac != null) {
                        dao.setPrimaryDevice(primaryMac)
                        LogBus.log("BluetoothDeviceManager -> Auto-assigned primary device: $primaryMac")
                    }
                }
                refreshActiveDevice()
                if (connectedAudioOrPeripheralFound) {
                    MyvuService.ensureStartedForHeadphones(context)
                }
            } catch (e: Exception) {
                LogBus.error("BluetoothDeviceManager -> Failed to sync paired devices", e)
            }
        }
    }

    private suspend fun seedGlassesFromPlaceholderOrPrefs(
        mac: String,
        name: String,
        connected: Boolean,
        battery: Int?
    ): BluetoothDeviceEntity {
        val placeholder = if (!mac.equals(PLACEHOLDER_GLASSES_MAC, ignoreCase = true)) {
            dao.getDevice(PLACEHOLDER_GLASSES_MAC)
        } else {
            null
        }
        return if (placeholder != null) {
            dao.deleteDevice(PLACEHOLDER_GLASSES_MAC)
            placeholder.copy(
                macAddress = mac,
                name = name.ifBlank { placeholder.name },
                deviceType = BluetoothDeviceType.SMART_GLASSES.name,
                isConnected = connected,
                batteryLevel = battery ?: placeholder.batteryLevel,
                lastConnectedTime = System.currentTimeMillis()
            )
        } else {
            BluetoothDeviceEntity(
                macAddress = mac,
                name = name,
                deviceType = BluetoothDeviceType.SMART_GLASSES.name,
                isConnected = connected,
                batteryLevel = battery,
                lastConnectedTime = System.currentTimeMillis(),
                tap1Action = CommonDeviceActions.normalize(Prefs.touchpadTapAction(context)),
                tap2Action = CommonDeviceActions.normalize(Prefs.touchpadDoubleTapAction(context)),
                tap3Action = CommonDeviceActions.normalize(Prefs.touchpadTripleTapAction(context)),
                swipeForwardAction = CommonDeviceActions.normalize(Prefs.touchpadSwipeForwardAction(context)),
                swipeBackwardAction = CommonDeviceActions.normalize(Prefs.touchpadSwipeBackwardAction(context)),
                longPressAction = CommonDeviceActions.normalize(Prefs.touchpadLongPressAction(context)),
                actionButtonAction = Prefs.glassesActionButtonAction(context),
                hudBrightness = (com.myvu.client.core.GlassesConfig.getBrightness(context) * 20).coerceIn(20, 100),
                activeListeningEnabled = Prefs.continuousDialogueEnabled(context)
            )
        }
    }

    private suspend fun seedNonGlassesFromDefault(
        mac: String,
        name: String,
        effectiveType: String,
        connected: Boolean,
        battery: Int?
    ): BluetoothDeviceEntity {
        val defaultRow = if (!mac.equals(DEFAULT_HEADPHONES_MAC, ignoreCase = true)) {
            dao.getDevice(DEFAULT_HEADPHONES_MAC)
        } else {
            null
        }
        return if (defaultRow != null) {
            dao.deleteDevice(DEFAULT_HEADPHONES_MAC)
            defaultRow.copy(
                macAddress = mac,
                name = name.ifBlank { defaultRow.name },
                deviceType = effectiveType,
                isConnected = connected,
                batteryLevel = battery ?: defaultRow.batteryLevel,
                lastConnectedTime = System.currentTimeMillis()
            )
        } else {
            BluetoothDeviceEntity(
                macAddress = mac,
                name = name,
                deviceType = effectiveType,
                isConnected = connected,
                batteryLevel = battery,
                lastConnectedTime = System.currentTimeMillis(),
                autoReadNotifications = true,
                notificationMode = DeviceNotificationMode.AUDIO_ONLY.name
            )
        }
    }

    private data class ConnectedAudioTargets(
        val macs: Set<String>,
        val names: Set<String>
    ) {
        fun matches(mac: String?, name: String?, alias: String? = null): Boolean {
            if (!mac.isNullOrBlank() && macs.any { it.equals(mac, ignoreCase = true) }) return true
            if (!name.isNullOrBlank() && names.any { it.equals(name.trim(), ignoreCase = true) }) return true
            if (!alias.isNullOrBlank() && names.any { it.equals(alias.trim(), ignoreCase = true) }) return true
            return false
        }
    }

    private fun readConnectedAudioOutputIdentifiers(): ConnectedAudioTargets {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return ConnectedAudioTargets(emptySet(), emptySet())
        val macs = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        val btOutputTypes = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26, // TYPE_BLE_HEADSET
            27, // TYPE_BLE_SPEAKER
            AudioDeviceInfo.TYPE_HEARING_AID
        )
        runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEach { info ->
                if (info.type in btOutputTypes) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        info.address.takeIf { it.isNotBlank() }?.let { macs.add(it) }
                    }
                    info.productName?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { names.add(it) }
                }
            }
        }
        return ConnectedAudioTargets(macs, names)
    }

    @SuppressLint("MissingPermission")
    private fun handleDeviceDiscovered(device: BluetoothDevice, advertisesGlasses: Boolean = false) {
        if (!hasBluetoothPermission()) return
        val mac = device.address
        // Many BLE devices advertise no name; keep them so the user can still pick them.
        val name = device.name ?: "Dispositivo ${mac.takeLast(5)}"
        // MYVU glasses are recognised by their service UUID even when the advertisement has no name.
        val type = if (advertisesGlasses) {
            BluetoothDeviceType.SMART_GLASSES
        } else {
            classifyDevice(name, device.bluetoothClass, mac)
        }

        val entity = BluetoothDeviceEntity(
            macAddress = mac,
            name = name,
            deviceType = type.name,
            isConnected = false,
            lastConnectedTime = System.currentTimeMillis()
        )

        val currentAll = _discoveredDevices.value.toMutableList()
        if (currentAll.none { it.macAddress.equals(mac, ignoreCase = true) }) {
            currentAll.add(entity)
            _discoveredDevices.value = currentAll
        }

        if (device.bondState == BluetoothDevice.BOND_NONE) {
            val currentUnbonded = _unbondedDiscoveredDevices.value.toMutableList()
            if (currentUnbonded.none { it.macAddress.equals(mac, ignoreCase = true) }) {
                currentUnbonded.add(entity)
                _unbondedDiscoveredDevices.value = currentUnbonded
            }
        }

        val configuredTarget = Prefs.targetMac(context).trim()
        if (configuredTarget.isNotEmpty() && mac.equals(configuredTarget, ignoreCase = true)) {
            if (bluetoothAdapter?.isDiscovering == true) {
                LogBus.bluetooth("BluetoothDeviceManager -> Target $mac found; cancelling classic discovery")
                bluetoothAdapter?.cancelDiscovery()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleBondStateChanged(device: BluetoothDevice, bondState: Int, prevBondState: Int) {
        val mac = device.address
        val name = device.name ?: "Dispositivo Bluetooth"
        LogBus.log("BluetoothDeviceManager -> Bond state changed for $name ($mac): $prevBondState -> $bondState")
        when (bondState) {
            BluetoothDevice.BOND_BONDED -> {
                LogBus.log("BluetoothDeviceManager -> Device bonded successfully: $name ($mac)")
                scope.launch {
                    val type = classifyDevice(name, device.bluetoothClass, mac)
                    val battery = readDeviceBattery(device)
                    val existing = dao.getDevice(mac)
                    val entity = (existing ?: if (type == BluetoothDeviceType.SMART_GLASSES) {
                        seedGlassesFromPlaceholderOrPrefs(mac, name, connected = false, battery = battery)
                    } else {
                        BluetoothDeviceEntity(
                            macAddress = mac,
                            name = name,
                            deviceType = type.name,
                            isConnected = false,
                            batteryLevel = battery,
                            lastConnectedTime = System.currentTimeMillis()
                        )
                    }).copy(name = name, batteryLevel = battery ?: existing?.batteryLevel)
                    dao.insertOrUpdate(entity)
                    _unbondedDiscoveredDevices.value = _unbondedDiscoveredDevices.value.filter {
                        !it.macAddress.equals(mac, ignoreCase = true)
                    }
                    if (dao.getPrimaryDevice() == null) {
                        setPrimaryDevice(mac)
                    }
                    refreshActiveDevice()
                }
            }
            BluetoothDevice.BOND_NONE -> {
                if (prevBondState == BluetoothDevice.BOND_BONDING) {
                    LogBus.warn("BluetoothDeviceManager -> Pairing failed or was cancelled for $name ($mac)")
                }
            }
            BluetoothDevice.BOND_BONDING -> {
                LogBus.log("BluetoothDeviceManager -> Pairing in progress for $name ($mac)...")
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleDeviceConnectionChanged(device: BluetoothDevice, connected: Boolean, battery: Int? = null) {
        scope.launch {
            val mac = device.address
            val name = device.name ?: "Dispositivo Bluetooth"
            val type = classifyDevice(name, device.bluetoothClass, mac)
            val batt = battery ?: readDeviceBattery(device)

            val existing = dao.getDevice(mac)
            val effectiveType = existing?.deviceType ?: type.name
            if (existing != null) {
                dao.updateConnectionState(mac, connected)
                if (batt != null && batt in 0..100) {
                    dao.updateBatteryLevel(mac, batt)
                }
            } else {
                val newEntity = if (effectiveType == BluetoothDeviceType.SMART_GLASSES.name) {
                    seedGlassesFromPlaceholderOrPrefs(mac, name, connected, batt)
                } else {
                    seedNonGlassesFromDefault(mac, name, type.name, connected, batt)
                }
                dao.insertOrUpdate(newEntity)
            }
            refreshActiveDevice()

            if (connected && effectiveType != BluetoothDeviceType.SMART_GLASSES.name) {
                MyvuService.ensureStartedForHeadphones(context)
            } else if (!connected && GeminiAudioRouter.isSessionActive()) {
                val activeMac = _activeDevice.value?.macAddress
                if (!anyConnectedCached || (activeMac != null && activeMac.equals(mac, ignoreCase = true))) {
                    GeminiAudioRouter.stopSession(context, "bluetooth_disconnected")
                }
            }
        }
    }

    /**
     * Mantiene sincronizado el estado de las gafas BLE en Room DB y los recursos dependientes
     * (sensores, MediaSession, TTS), garantizando sincronización con [Prefs].
     */
    fun setGlassesConnected(mac: String?, connected: Boolean) {
        scope.launch {
            try {
                val target = mac?.takeIf { it.isNotBlank() }
                    ?: Prefs.targetMac(context).takeIf { it.isNotBlank() }
                    ?: dao.getAllDevices().find { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }?.macAddress
                    ?: if (connected) PLACEHOLDER_GLASSES_MAC else return@launch

                val existing = dao.getDevice(target)
                val saved = if (existing != null) {
                    val updated = existing.copy(
                        deviceType = BluetoothDeviceType.SMART_GLASSES.name,
                        isConnected = connected,
                        lastConnectedTime = if (connected) System.currentTimeMillis() else existing.lastConnectedTime
                    )
                    dao.insertOrUpdate(updated)
                    updated
                } else if (connected) {
                    val entity = seedGlassesFromPlaceholderOrPrefs(target, "Meizu MYVU AR", true, null)
                    dao.insertOrUpdate(entity)
                    entity
                } else {
                    null
                }
                if (connected) {
                    dao.markGlassesDisconnectedExcept(target)
                    if (!target.equals(PLACEHOLDER_GLASSES_MAC, ignoreCase = true)) {
                        Prefs.setTargetMac(context, target)
                    }
                    saved?.let { syncPrefsFromGlasses(it) }
                }
                refreshActiveDevice()
            } catch (e: Exception) {
                LogBus.trace("BluetoothDeviceManager -> setGlassesConnected skipped: ${e.message}")
            }
        }
    }

    private fun syncPrefsFromGlasses(dev: BluetoothDeviceEntity) {
        Prefs.setTouchpadTapAction(context, CommonDeviceActions.normalize(dev.tap1Action))
        Prefs.setTouchpadDoubleTapAction(context, CommonDeviceActions.normalize(dev.tap2Action))
        Prefs.setTouchpadTripleTapAction(context, CommonDeviceActions.normalize(dev.tap3Action))
        Prefs.setTouchpadSwipeForwardAction(context, CommonDeviceActions.normalize(dev.swipeForwardAction))
        Prefs.setTouchpadSwipeBackwardAction(context, CommonDeviceActions.normalize(dev.swipeBackwardAction))
        Prefs.setTouchpadLongPressAction(context, CommonDeviceActions.normalize(dev.longPressAction))
        Prefs.setGlassesActionButtonAction(context, dev.actionButtonAction.ifBlank { "VOICE_AI_FIXED" })
    }

    @SuppressLint("MissingPermission")
    fun readDeviceBattery(device: BluetoothDevice): Int? {
        return try {
            val method = device.javaClass.getMethod("getBatteryLevel")
            val level = method.invoke(device) as? Int
            if (level != null && level in 0..100) level else null
        } catch (_: Throwable) {
            null
        }
    }

    fun handleDeviceBatteryChanged(mac: String, battery: Int) {
        if (battery !in 0..100) return
        scope.launch {
            dao.updateBatteryLevel(mac, battery)
            refreshActiveDevice()
        }
    }

    fun updateGlassesBatteryLevel(mac: String?, battery: Int) {
        if (battery !in 0..100) return
        scope.launch {
            try {
                val target = mac?.takeIf { it.isNotBlank() }
                    ?: dao.getConnectedDeviceByType(BluetoothDeviceType.SMART_GLASSES.name)?.macAddress
                    ?: dao.getAllDevices().find { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }?.macAddress

                if (target != null) {
                    dao.updateBatteryLevel(target, battery)
                    LogBus.log("BluetoothDeviceManager -> Updated glasses battery: $battery% for $target")
                } else {
                    val defaultMac = Prefs.targetMac(context).ifBlank { PLACEHOLDER_GLASSES_MAC }
                    val entity = seedGlassesFromPlaceholderOrPrefs(defaultMac, "Meizu MYVU AR", true, battery)
                    dao.insertOrUpdate(entity)
                }
                refreshActiveDevice()
            } catch (e: Exception) {
                LogBus.warn("BluetoothDeviceManager -> Failed to update glasses battery: ${e.message}")
            }
        }
    }

    fun syncGlassesBrightnessAsync(brightness1to5: Int) {
        val clamped = brightness1to5.coerceIn(1, 5)
        scope.launch {
            try {
                val configured = Prefs.targetMac(context).takeIf { it.isNotBlank() }
                val target = configured
                    ?: dao.getConnectedDeviceByType(BluetoothDeviceType.SMART_GLASSES.name)?.macAddress
                    ?: dao.getAllDevices().find { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }?.macAddress
                    ?: return@launch
                val existing = dao.getDevice(target) ?: return@launch
                dao.insertOrUpdate(existing.copy(hudBrightness = clamped * 20))
                refreshActiveDevice()
            } catch (e: Exception) {
                LogBus.trace("BluetoothDeviceManager -> syncGlassesBrightnessAsync skipped: ${e.message}")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshAllDeviceBatteries() {
        if (!hasBluetoothPermission()) return
        scope.launch {
            try {
                val bonded = bluetoothAdapter?.bondedDevices ?: emptySet()
                for (bDevice in bonded) {
                    val battery = readDeviceBattery(bDevice)
                    if (battery != null && battery in 0..100) {
                        dao.updateBatteryLevel(bDevice.address, battery)
                    }
                }
                // Check if glasses are connected via ConnectionManager
                val glassesInfo = MyvuService.activeConnection()?.glassesInfo()
                if (glassesInfo != null && glassesInfo.battery in 0..100) {
                    val glassesMac = glassesInfo.btMac.takeIf { it.isNotBlank() } ?: Prefs.targetMac(context)
                    if (glassesMac.isNotBlank()) {
                        dao.updateBatteryLevel(glassesMac, glassesInfo.battery)
                    }
                }
                refreshActiveDevice()
            } catch (e: Exception) {
                LogBus.warn("BluetoothDeviceManager -> Error refreshing device batteries: ${e.message}")
            }
        }
    }

    suspend fun refreshActiveDevice() {
        val allDevices = dao.getAllDevices()
        val connectedDevices = dao.getConnectedDevices()
        val active = connectedDevices.firstOrNull { it.isPrimary } ?: connectedDevices.firstOrNull()
        _activeDevice.value = active
        activeDeviceLoaded = true

        val configuredMac = Prefs.targetMac(context).trim()
        val glassesList = allDevices.filter { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }
        activeGlassesCached = connectedDevices.firstOrNull { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name && it.isPrimary }
            ?: connectedDevices.firstOrNull { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }
            ?: glassesList.firstOrNull { it.isPrimary }
            ?: glassesList.firstOrNull { configuredMac.isNotEmpty() && it.macAddress.equals(configuredMac, ignoreCase = true) }
            ?: glassesList.firstOrNull()

        val nonGlassesConnected = connectedDevices.filter { it.deviceType != BluetoothDeviceType.SMART_GLASSES.name }
        val nonGlassesAll = allDevices.filter { it.deviceType != BluetoothDeviceType.SMART_GLASSES.name }
        activeNonGlassesCached = nonGlassesConnected.firstOrNull { it.isPrimary }
            ?: nonGlassesConnected.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
            ?: nonGlassesConnected.firstOrNull()
            ?: nonGlassesAll.firstOrNull { it.isPrimary }
            ?: nonGlassesAll.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
            ?: nonGlassesAll.firstOrNull()

        hasConnectedHeadphonesCached = nonGlassesConnected.isNotEmpty()
        preferredAudioCached = connectedDevices.firstOrNull { it.isPrimary }
            ?: connectedDevices.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
            ?: connectedDevices.firstOrNull { it.deviceType == BluetoothDeviceType.GENERIC.name }
            ?: connectedDevices.firstOrNull { it.deviceType == BluetoothDeviceType.SMART_GLASSES.name }
            ?: connectedDevices.firstOrNull()

        val hasConnected = connectedDevices.isNotEmpty() || MyvuService.activeConnection()?.state == ConnectionState.READY
        anyConnectedCached = hasConnected
        HealthService.syncWithConnectedDevices(context, hasConnected)
        MyvuService.syncIdleResources(hasConnected)
    }

    fun getActiveGlasses(): BluetoothDeviceEntity? = activeGlassesCached

    fun getActiveNonGlassesDevice(): BluetoothDeviceEntity? = activeNonGlassesCached

    fun getPreferredAudioTarget(): BluetoothDeviceEntity? = preferredAudioCached ?: _activeDevice.value

    fun isPrimaryDeviceHeadphones(): Boolean {
        val active = _activeDevice.value ?: return false
        return active.isPrimary && active.deviceType != BluetoothDeviceType.SMART_GLASSES.name
    }

    fun hasConnectedHeadphones(): Boolean = hasConnectedHeadphonesCached

    fun hasAnyConnectedDevice(): Boolean {
        return anyConnectedCached ||
            _activeDevice.value != null ||
            MyvuService.activeConnection()?.state == ConnectionState.READY
    }

    /** True once [_activeDevice] mirrors the DB; every connection/settings write refreshes it. */
    @Volatile
    private var activeDeviceLoaded = false

    /**
     * Per-device active listening flag. Returns `false` (disabled) unless the device
     * entity has `activeListeningEnabled = true`. Falls back to the global Prefs flag
     * if no connected device is found (for backward-compatibility).
     */
    suspend fun isActiveListeningEnabled(): Boolean {
        val device = dao.getActiveConnectedDevice()
        return device?.activeListeningEnabled ?: Prefs.continuousDialogueEnabled(context)
    }

    /**
     * Synchronous variant for callers outside a coroutine (main thread, Handler Runnables).
     * Reads the cached [activeDevice]; it only blocks on the DB before the first refresh.
     */
    fun isActiveListeningEnabledBlocking(): Boolean {
        if (activeDeviceLoaded) {
            return _activeDevice.value?.activeListeningEnabled ?: Prefs.continuousDialogueEnabled(context)
        }
        return kotlinx.coroutines.runBlocking { isActiveListeningEnabled() }
    }

    /**
     * Inactivates all devices in the database, setting isConnected = false.
     * Used for total disconnection and full system shutdown.
     */
    suspend fun markAllDevicesDisconnected() {
        dao.markAllDisconnected()
        _activeDevice.value = null
        preferredAudioCached = null
        hasConnectedHeadphonesCached = false
        activeDeviceLoaded = true
        anyConnectedCached = false
        val updated = dao.getAllDevices()
        _discoveredDevices.value = updated
        refreshActiveDevice()
        HealthService.syncWithConnectedDevices(context, false)
        MyvuService.syncIdleResources(false)
        LogBus.log("BluetoothDeviceManager: All devices marked as disconnected in database")
    }

    /** Called from the service on the main thread: the Room write runs on the manager scope, not here. */
    fun markAllDevicesDisconnectedAsync() {
        scope.launch { markAllDevicesDisconnected() }
    }

    /**
     * Start Bluetooth Classic & BLE discovery with an automatic 12-second safety timeout
     * to prevent CPU and radio power drain.
     */
    @SuppressLint("MissingPermission")
    fun startScanning() {
        if (!hasBluetoothPermission() || !hasScanPermission()) return
        if (_isScanning.value) stopScanning()
        _discoveredDevices.value = emptyList()
        _unbondedDiscoveredDevices.value = emptyList()
        _isScanning.value = true
        scanHandler.removeCallbacks(scanTimeoutRunnable)
        scanHandler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS)
        bluetoothAdapter?.startDiscovery()
        // Unfiltered BLE scan so watches and other BLE-only devices show up next to classic ones.
        // Stopped by the same timeout as classic discovery.
        runCatching {
            val scanner = bluetoothAdapter?.bluetoothLeScanner
            if (scanner != null) {
                scanner.startScan(
                    null,
                    android.bluetooth.le.ScanSettings.Builder()
                        .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_POWER)
                        .build(),
                    leScanCallback
                )
                leScanActive = true
            }
        }.onFailure {
            leScanActive = false
            LogBus.warn("BluetoothDeviceManager -> BLE scan not started: ${it.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScanning() {
        scanHandler.removeCallbacks(scanTimeoutRunnable)
        val wasScanning = _isScanning.value
        _isScanning.value = false
        if (!hasBluetoothPermission()) return
        val adapter = bluetoothAdapter ?: return
        if (wasScanning || (hasScanPermission() && runCatching { adapter.isDiscovering }.getOrDefault(false))) {
            runCatching { adapter.cancelDiscovery() }
        }
        if (leScanActive && hasScanPermission()) {
            leScanActive = false
            runCatching { adapter.bluetoothLeScanner?.stopScan(leScanCallback) }
        } else {
            leScanActive = false
        }
    }

    private val leScanCallback = object : android.bluetooth.le.ScanCallback() {
        override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
            // Callbacks arrive on a binder thread; hop to the main thread like the classic receiver's list updates.
            val glasses = com.myvu.client.transport.ble.GlassesScanner.advertisesGlasses(result)
            scanHandler.post { handleDeviceDiscovered(result.device, advertisesGlasses = glasses) }
        }
    }

    suspend fun registerDevice(device: BluetoothDeviceEntity) {
        dao.insertOrUpdate(device)
        refreshActiveDevice()
    }

    suspend fun updateDeviceGestures(
        mac: String,
        tap1: String,
        tap2: String,
        tap3: String,
        longPress: String,
        tts: Boolean,
        readNotifs: Boolean,
        notificationMode: String = if (readNotifs) DeviceNotificationMode.AUDIO_ONLY.name else DeviceNotificationMode.NONE.name,
        activeListening: Boolean? = null
    ) {
        val dev = dao.getDevice(mac) ?: BluetoothDeviceEntity(
            macAddress = mac,
            name = "Dispositivo Bluetooth",
            deviceType = BluetoothDeviceType.HEADPHONES.name
        )
        dao.insertOrUpdate(
            dev.copy(
                tap1Action = CommonDeviceActions.normalize(tap1),
                tap2Action = CommonDeviceActions.normalize(tap2),
                tap3Action = CommonDeviceActions.normalize(tap3),
                longPressAction = CommonDeviceActions.normalize(longPress),
                ttsEnabled = tts,
                autoReadNotifications = readNotifs,
                notificationMode = notificationMode,
                activeListeningEnabled = activeListening ?: dev.activeListeningEnabled
            )
        )
        refreshActiveDevice()
    }

    suspend fun updateGlassesGestures(
        mac: String,
        tap: String,
        doubleTap: String,
        tripleTap: String,
        swipeForward: String,
        swipeBackward: String,
        longPress: String,
        actionButton: String = "VOICE_AI_FIXED",
        hudBrightness: Int = 80,
        notificationMode: String = DeviceNotificationMode.BOTH.name,
        activeListening: Boolean? = null
    ) {
        val resolvedMac = mac.takeIf { it.isNotBlank() }
            ?: Prefs.targetMac(context).takeIf { it.isNotBlank() }
            ?: dao.getConnectedDeviceByType(BluetoothDeviceType.SMART_GLASSES.name)?.macAddress
            ?: dao.getAllDevices().find {
                it.deviceType == BluetoothDeviceType.SMART_GLASSES.name ||
                    it.name.contains("MYVU", ignoreCase = true)
            }?.macAddress
            ?: PLACEHOLDER_GLASSES_MAC

        val dev = (if (mac.isNotBlank()) dao.getDevice(mac) else null)
            ?: dao.getDevice(resolvedMac)
            ?: dao.getAllDevices().find {
                it.deviceType == BluetoothDeviceType.SMART_GLASSES.name ||
                    it.name.contains("MYVU", ignoreCase = true)
            }

        val cTap = CommonDeviceActions.normalize(tap)
        val cDouble = CommonDeviceActions.normalize(doubleTap)
        val cTriple = CommonDeviceActions.normalize(tripleTap)
        val cForward = CommonDeviceActions.normalize(swipeForward)
        val cBackward = CommonDeviceActions.normalize(swipeBackward)
        val cLong = CommonDeviceActions.normalize(longPress)

        val finalMac = dev?.macAddress ?: resolvedMac
        val entityToSave = (dev ?: BluetoothDeviceEntity(
            macAddress = finalMac,
            name = "Meizu MYVU AR",
            deviceType = BluetoothDeviceType.SMART_GLASSES.name
        )).copy(
            macAddress = finalMac,
            deviceType = BluetoothDeviceType.SMART_GLASSES.name,
            tap1Action = cTap,
            tap2Action = cDouble,
            tap3Action = cTriple,
            swipeForwardAction = cForward,
            swipeBackwardAction = cBackward,
            longPressAction = cLong,
            actionButtonAction = actionButton,
            hudBrightness = hudBrightness,
            notificationMode = notificationMode,
            activeListeningEnabled = activeListening ?: dev?.activeListeningEnabled ?: false
        )
        dao.insertOrUpdate(entityToSave)

        if (!finalMac.equals(PLACEHOLDER_GLASSES_MAC, ignoreCase = true)) {
            dao.deleteDevice(PLACEHOLDER_GLASSES_MAC)
            Prefs.setTargetMac(context, finalMac)
        }
        syncPrefsFromGlasses(entityToSave)
        refreshActiveDevice()
    }

    suspend fun updateDeviceNotificationMode(mac: String, notificationMode: String) {
        val dev = dao.getDevice(mac) ?: return
        dao.insertOrUpdate(
            dev.copy(
                notificationMode = notificationMode,
                autoReadNotifications = (notificationMode == DeviceNotificationMode.AUDIO_ONLY.name ||
                    notificationMode == DeviceNotificationMode.BOTH.name)
            )
        )
        refreshActiveDevice()
    }

    @SuppressLint("MissingPermission")
    fun pairDevice(mac: String): Boolean {
        if (!hasBluetoothPermission()) {
            LogBus.warn("BluetoothDeviceManager -> Missing Bluetooth permission for pairing")
            return false
        }
        val adapter = bluetoothAdapter ?: return false
        return try {
            val dev = adapter.getRemoteDevice(mac)
            if (dev.bondState == BluetoothDevice.BOND_NONE) {
                LogBus.log("BluetoothDeviceManager -> Requesting createBond() for ${dev.name ?: mac} ($mac)")
                dev.createBond()
            } else {
                LogBus.log("BluetoothDeviceManager -> Device $mac already bonded or bonding (${dev.bondState})")
                true
            }
        } catch (e: Exception) {
            LogBus.error("BluetoothDeviceManager -> Failed to start pairing with $mac", e)
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun unpairDevice(mac: String): Boolean {
        if (!hasBluetoothPermission()) return false
        val adapter = bluetoothAdapter ?: return false
        return try {
            val dev = adapter.getRemoteDevice(mac)
            val removeBondMethod = dev.javaClass.getMethod("removeBond")
            val result = removeBondMethod.invoke(dev) as? Boolean ?: false
            LogBus.log("BluetoothDeviceManager -> removeBond for $mac: $result")
            // Only forget the row once the bond is really gone; otherwise syncPairedDevices() brings it back.
            if (result) {
                scope.launch {
                    dao.deleteDevice(mac)
                    refreshActiveDevice()
                }
            }
            result
        } catch (e: Exception) {
            LogBus.warn("BluetoothDeviceManager -> Could not unpair $mac: ${e.message}")
            false
        }
    }

    /** Drops one headset or speaker link. Leaves other devices and the glasses service alone. */
    @SuppressLint("MissingPermission")
    fun disconnectAudioDevice(mac: String) {
        if (!hasBluetoothPermission()) return
        val dev = bluetoothAdapter?.getRemoteDevice(mac) ?: return
        getAudioProfiles()?.disconnect(dev)
        scope.launch {
            dao.updateConnectionState(mac, false)
            refreshActiveDevice()
        }
    }

    suspend fun setPrimaryDevice(mac: String) {
        try {
            dao.setPrimaryDevice(mac)
            Prefs.setPrimaryDeviceMac(context, mac)
            val dev = dao.getDevice(mac)
            if (dev?.deviceType == BluetoothDeviceType.SMART_GLASSES.name) {
                if (!mac.equals(PLACEHOLDER_GLASSES_MAC, ignoreCase = true)) {
                    Prefs.setTargetMac(context, mac)
                }
                syncPrefsFromGlasses(dev)
            }
            LogBus.log("BluetoothDeviceManager -> Set primary device: ${dev?.name ?: mac} ($mac)")
            refreshActiveDevice()
        } catch (e: Exception) {
            LogBus.error("BluetoothDeviceManager -> Failed to set primary device: $mac", e)
        }
    }

    suspend fun getPrimaryDevice(): BluetoothDeviceEntity? {
        return dao.getPrimaryDevice()
    }

    private var audioProfiles: AudioProfiles? = null

    @Synchronized
    private fun getAudioProfiles(): AudioProfiles? {
        val adapter = bluetoothAdapter ?: return null
        if (audioProfiles == null) {
            audioProfiles = AudioProfiles(context, adapter, Prefs.targetMac(context), null)
        }
        return audioProfiles
    }

    /**
     * Connects a device with clean switch:
     * Disconnects any currently connected device and disables its services
     * before connecting the new device.
     */
    suspend fun connectDeviceWithCleanSwitch(targetDevice: BluetoothDeviceEntity, onComplete: ((Boolean) -> Unit)? = null) {
        try {
            stopScanning()
            val currentActive = dao.getActiveConnectedDevice()

            // Step 1: Disconnect and disable services of the previous device
            if (currentActive != null && !currentActive.macAddress.equals(targetDevice.macAddress, ignoreCase = true)) {
                LogBus.log("BluetoothDeviceManager -> Clean Switch: Disconnecting previous device ${currentActive.name} (${currentActive.macAddress})")

                // Disable previous glasses connection if it was active
                val conn = MyvuService.activeConnection()
                if (conn != null && conn.state() != ConnectionState.IDLE) {
                    conn.disconnectForSwitch()
                }

                // Release audio SCO channels & previous headphone audio profiles
                com.myvu.client.app.feature.TouchGestureManager.releaseBluetoothSco(context)
                if (currentActive.deviceType == BluetoothDeviceType.HEADPHONES.name || currentActive.deviceType == BluetoothDeviceType.GENERIC.name) {
                    try {
                        val prevDevice = bluetoothAdapter?.getRemoteDevice(currentActive.macAddress)
                        getAudioProfiles()?.disconnect(prevDevice)
                    } catch (e: Exception) {
                        LogBus.warn("BluetoothDeviceManager -> Could not disconnect previous audio profile: ${e.message}")
                    }
                }

                // Update database: previous device is now disconnected
                dao.updateConnectionState(currentActive.macAddress, false)

                // Short stabilization pause to allow Android BT stack to close ACL and channels cleanly
                kotlinx.coroutines.delay(250L)
            }

            // Step 2: Connect the new target device according to its primary connection type
            LogBus.log("BluetoothDeviceManager -> Clean Switch: Connecting new device ${targetDevice.name} (${targetDevice.macAddress}) [${targetDevice.deviceType}]")

            when (targetDevice.deviceType) {
                BluetoothDeviceType.SMART_GLASSES.name -> {
                    Prefs.setAutoReconnectEnabled(context, true)
                    val macToConnect = targetDevice.macAddress.takeUnless { it.equals(PLACEHOLDER_GLASSES_MAC, ignoreCase = true) }.orEmpty()
                    Prefs.setTargetMac(context, macToConnect)
                    val startIntent = Intent(context, MyvuService::class.java).apply {
                        action = MyvuService.ACTION_START
                        if (macToConnect.isNotEmpty()) putExtra(MyvuService.EXTRA_MAC, macToConnect)
                        putExtra(MyvuService.EXTRA_USER_INITIATED, true)
                    }
                    ContextCompat.startForegroundService(context, startIntent)
                }
                else -> {
                    // Classic Bluetooth Audio (Headphones / Earbuds / Generic Wearable):
                    // Stop background glasses auto-reconnect so radio stays low-power while headphones are primary.
                    Prefs.setAutoReconnectEnabled(context, false)
                    ServiceWatchdogReceiver.cancelWatchdog(context)
                    val adapter = bluetoothAdapter
                    if (adapter != null && adapter.isEnabled) {
                        try {
                            val bDev = adapter.getRemoteDevice(targetDevice.macAddress)
                            getAudioProfiles()?.connect(bDev)
                        } catch (e: Exception) {
                            LogBus.warn("BluetoothDeviceManager -> Could not connect audio profiles: ${e.message}")
                        }
                    }
                    dao.markOthersDisconnected(targetDevice.macAddress)
                    dao.updateConnectionState(targetDevice.macAddress, true)
                    dao.setPrimaryDevice(targetDevice.macAddress)
                    Prefs.setPrimaryDeviceMac(context, targetDevice.macAddress)
                    MyvuService.ensureStartedForHeadphones(context)
                    MyvuService.reclaimMediaSessionPriority()
                }
            }

            refreshActiveDevice()
            onComplete?.invoke(true)
        } catch (e: Exception) {
            LogBus.error("BluetoothDeviceManager -> Error during clean switch connection", e)
            onComplete?.invoke(false)
        }
    }

    fun getAllDevicesFlow() = dao.getAllDevicesFlow()

    companion object {
        const val PLACEHOLDER_GLASSES_MAC = "MYVU-GLASSES-01"
        const val DEFAULT_HEADPHONES_MAC = "HEADPHONES-DEFAULT"

        @Volatile
        private var INSTANCE: BluetoothDeviceManager? = null

        fun getInstance(context: Context): BluetoothDeviceManager {
            val appCtx = context.applicationContext
            val current = INSTANCE
            if (current != null && current.context === appCtx) return current
            return synchronized(this) {
                val checked = INSTANCE
                if (checked != null && checked.context === appCtx) checked
                else BluetoothDeviceManager(appCtx).also { INSTANCE = it }
            }
        }

        /**
         * Regla pura para decidir si un ACL_DISCONNECTED clásico debe marcar desconectado el dispositivo en DB.
         * Si las gafas mantienen el enlace BLE READY, un corte del perfil de audio clásico no debe marcarlas caídas.
         */
        fun shouldIgnoreClassicAclDisconnect(
            mac: String?,
            targetGlassesMac: String?,
            bleState: ConnectionState?
        ): Boolean {
            if (mac.isNullOrBlank() || targetGlassesMac.isNullOrBlank()) return false
            return bleState == ConnectionState.READY && mac.equals(targetGlassesMac, ignoreCase = true)
        }

        fun classifyDeviceSimple(
            name: String?,
            bluetoothClass: BluetoothClass?,
            configuredMac: String? = null,
            macAddress: String? = null
        ): BluetoothDeviceType {
            val cleanName = (name ?: "").lowercase()

            // 1. Check if it is the configured or recognized Smart Glasses
            if (macAddress != null && configuredMac != null &&
                macAddress.equals(configuredMac, ignoreCase = true) && configuredMac.isNotBlank()) {
                return BluetoothDeviceType.SMART_GLASSES
            }
            if (cleanName.contains("myvu") || cleanName.contains("glasses") || cleanName.contains("rayneo") ||
                cleanName.contains("rokid") || cleanName.contains("xreal")) {
                return BluetoothDeviceType.SMART_GLASSES
            }

            // 2. Check Audio / Video device classes for Headphones / Earbuds / Headsets
            if (bluetoothClass != null) {
                val major = bluetoothClass.majorDeviceClass
                val deviceClass = bluetoothClass.deviceClass
                if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) {
                    return BluetoothDeviceType.HEADPHONES
                }
                if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE ||
                    deviceClass == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER) {
                    return BluetoothDeviceType.HEADPHONES
                }
            }

            // 3. Keyword heuristics in device name
            val headphoneKeywords = listOf(
                "buds", "airpods", "freebuds", "headset", "headphones", "earbuds", "earphone",
                "audio", "wh-", "wf-", "tune", "soundcore", "galaxy buds", "redmi", "anker",
                "jbl", "sony", "bose", "sennheiser", "beats", "shokz", "tws", "qcy", "haylou",
                "jabot", "airpod", "headphone"
            )
            if (headphoneKeywords.any { cleanName.contains(it) }) {
                return BluetoothDeviceType.HEADPHONES
            }

            return BluetoothDeviceType.GENERIC
        }

        const val SCAN_TIMEOUT_MS: Long = 10000L

        fun parseAppleBatteryArgs(args: Array<*>?): Int? {
            if (args == null || args.size < 3) return null
            return try {
                val key = (args[1] as? Number)?.toInt() ?: return null
                if (key == 1) {
                    val level0to9 = (args[2] as? Number)?.toInt() ?: return null
                    if (level0to9 in 0..9) {
                        (level0to9 + 1) * 10
                    } else null
                } else null
            } catch (_: Throwable) {
                null
            }
        }
    }
}
