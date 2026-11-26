package com.myvu.client.ui.device

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.database.AppDatabase
import com.myvu.client.service.BluetoothDeviceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

data class HeadphoneUiState(
    val loaded: Boolean = false,
    val dirty: Boolean = false,
    val name: String = "Auriculares Bluetooth",
    val mac: String = "",
    val battery: String = "--",
    val tap1: String = DEFAULT_TAP1,
    val tap2: String = DEFAULT_TAP2,
    val tap3: String = DEFAULT_TAP3,
    val longPress: String = DEFAULT_LONG,
    val tts: Boolean = true,
    val autoRead: Boolean = true,
    val activeListening: Boolean = false,
    val forceGeminiSco: Boolean = true,
    val keepLiveAudioOnScreenOff: Boolean = true,
    val notificationMode: DeviceNotificationMode = DeviceNotificationMode.AUDIO_ONLY
) {
    companion object {
        const val DEFAULT_TAP1 = "MEDIA_PLAY_PAUSE"
        const val DEFAULT_TAP2 = "LAUNCH_GEMINI"
        const val DEFAULT_TAP3 = "LAUNCH_PHONE_ASSISTANT"
        const val DEFAULT_LONG = "CREATE_AI_NOTE"
    }
}

/** Lógica de la pantalla de ajustes de audífonos y dispositivos BT no-gafas. */
class HeadphoneSettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(HeadphoneUiState())
    val state: StateFlow<HeadphoneUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var targetMac: String = ""
    private var currentDevice: BluetoothDeviceEntity? = null
    private val ctx get() = getApplication<Application>()

    fun edit(transform: (HeadphoneUiState) -> HeadphoneUiState) = _state.update { transform(it).copy(dirty = true) }

    /** El interruptor de lectura en voz y el modo de notificación son dos vistas del mismo dato: se mantienen alineados. */
    fun setNotificationMode(mode: DeviceNotificationMode) =
        edit { it.copy(notificationMode = mode, autoRead = mode.isAudioNotificationEnabled()) }

    fun setAutoRead(on: Boolean) = edit {
        val mode = when {
            on && !it.notificationMode.isAudioNotificationEnabled() -> DeviceNotificationMode.AUDIO_ONLY
            !on && it.notificationMode.isAudioNotificationEnabled() -> DeviceNotificationMode.NONE
            else -> it.notificationMode
        }
        it.copy(autoRead = on, notificationMode = mode)
    }

    suspend fun load(extraMac: String?) {
        targetMac = extraMac.orEmpty()
        val dao = AppDatabase.getInstance(ctx).bluetoothDeviceDao()
        val device = withContext(Dispatchers.IO) {
            if (targetMac.isNotEmpty()) dao.getDevice(targetMac)
            else {
                // Solo dispositivos no-gafas (audífonos o BT genéricos): omitir placeholder si ya hay dispositivos reales.
                val allNonGlasses = dao.getAllDevices().filter { it.deviceType != BluetoothDeviceType.SMART_GLASSES.name }
                val realNonGlasses = allNonGlasses.filterNot {
                    it.macAddress.equals(BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC, ignoreCase = true)
                }
                val nonGlasses = realNonGlasses.ifEmpty { allNonGlasses }
                val connected = nonGlasses.filter { it.isConnected }
                connected.firstOrNull { it.isPrimary }
                    ?: connected.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
                    ?: connected.firstOrNull()
                    ?: nonGlasses.firstOrNull { it.isPrimary }
                    ?: nonGlasses.firstOrNull { it.deviceType == BluetoothDeviceType.HEADPHONES.name }
                    ?: nonGlasses.firstOrNull()
            }
        }
        val forceSco = Prefs.isGeminiForceScoEnabled(ctx)
        val keepLiveAudio = Prefs.isGeminiKeepLiveAudioOnScreenOff(ctx)
        if (device != null) {
            currentDevice = device
            targetMac = device.macAddress
            val mode = when {
                device.notificationMode.isNotEmpty() -> DeviceNotificationMode.fromId(device.notificationMode)
                device.autoReadNotifications -> DeviceNotificationMode.AUDIO_ONLY
                else -> DeviceNotificationMode.NONE
            }
            _state.value = HeadphoneUiState(
                loaded = true,
                name = device.name,
                mac = device.macAddress,
                battery = device.batteryLevel?.takeIf { it in 0..100 }?.let { "$it%" } ?: "--",
                tap1 = CommonDeviceActions.normalize(device.tap1Action.ifEmpty { HeadphoneUiState.DEFAULT_TAP1 }),
                tap2 = CommonDeviceActions.normalize(device.tap2Action.ifEmpty { HeadphoneUiState.DEFAULT_TAP2 }),
                tap3 = CommonDeviceActions.normalize(device.tap3Action.ifEmpty { HeadphoneUiState.DEFAULT_TAP3 }),
                longPress = CommonDeviceActions.normalize(device.longPressAction.ifEmpty { HeadphoneUiState.DEFAULT_LONG }),
                tts = device.ttsEnabled,
                autoRead = device.isAudioNotificationEnabled(),
                activeListening = device.activeListeningEnabled,
                forceGeminiSco = forceSco,
                keepLiveAudioOnScreenOff = keepLiveAudio,
                notificationMode = mode
            )
        } else {
            val bonded = findBondedAudioDevice()
            val mac = targetMac.ifEmpty { bonded?.first ?: BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC }
            targetMac = mac
            _state.value = HeadphoneUiState(
                loaded = true,
                name = bonded?.second ?: "Auriculares Bluetooth",
                mac = mac,
                forceGeminiSco = forceSco,
                keepLiveAudioOnScreenOff = keepLiveAudio
            )
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun findBondedAudioDevice(): Pair<String, String?>? = try {
        val bm = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager
        val adapter = bm?.adapter
        adapter?.bondedDevices?.find {
            val cls = it.bluetoothClass?.majorDeviceClass
            val n = it.name ?: ""
            cls == android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO ||
                n.contains("buds", true) || n.contains("pods", true) || n.contains("head", true)
        }?.let { it.address to it.name }
    } catch (_: SecurityException) { null }

    /** Solo refresca la batería mostrada (al volver a la pantalla), sin tocar lo editado. */
    suspend fun refreshBattery() {
        val mac = targetMac.ifBlank { return }
        val dev = withContext(Dispatchers.IO) { AppDatabase.getInstance(ctx).bluetoothDeviceDao().getDevice(mac) } ?: return
        val battery = dev.batteryLevel?.takeIf { it in 0..100 }?.let { "$it%" } ?: "--"
        _state.update { it.copy(battery = battery) }
    }

    fun sendTestVoice() {
        com.myvu.client.core.TextToSpeechHelper.init(ctx)
        com.myvu.client.core.TextToSpeechHelper.speak(
            "Hola, la síntesis de voz en tus auriculares está configurada y lista para recibir comandos.", context = ctx
        )
        _messages.tryEmit("Reproduciendo prueba de voz en tus auriculares…")
    }

    fun sendTestNotification() {
        _messages.tryEmit(
            DeviceNotificationTester.run(
                ctx, _state.value.notificationMode,
                hudTitle = "Notificación en Auriculares",
                hudBody = "Recepción en pantalla HUD activada.",
                speech = "Notificación de prueba en tus auriculares: mensaje recibido con éxito.",
                audioIcon = "🎧"
            )
        )
    }

    suspend fun save(): Boolean {
        val s = _state.value
        if (!s.loaded) return false
        Prefs.setGeminiForceScoEnabled(ctx, s.forceGeminiSco)
        Prefs.setGeminiKeepLiveAudioOnScreenOff(ctx, s.keepLiveAudioOnScreenOff)
        val readNotifs = s.autoRead || s.notificationMode == DeviceNotificationMode.AUDIO_ONLY ||
            s.notificationMode == DeviceNotificationMode.BOTH
        val dao = AppDatabase.getInstance(ctx).bluetoothDeviceDao()
        val mac = targetMac.ifBlank { BluetoothDeviceManager.DEFAULT_HEADPHONES_MAC }
        val base = currentDevice ?: withContext(Dispatchers.IO) { dao.getDevice(mac) } ?: BluetoothDeviceEntity(
            macAddress = mac,
            name = s.name.ifBlank { "Auriculares Bluetooth" },
            deviceType = BluetoothDeviceType.HEADPHONES.name
        )
        val updated = base.copy(
            tap1Action = CommonDeviceActions.normalize(s.tap1),
            tap2Action = CommonDeviceActions.normalize(s.tap2),
            tap3Action = CommonDeviceActions.normalize(s.tap3),
            longPressAction = CommonDeviceActions.normalize(s.longPress),
            ttsEnabled = s.tts,
            autoReadNotifications = readNotifs,
            notificationMode = s.notificationMode.id,
            activeListeningEnabled = s.activeListening
        )
        withContext(Dispatchers.IO) { dao.insertOrUpdate(updated) }
        currentDevice = updated
        BluetoothDeviceManager.getInstance(ctx).refreshActiveDevice()
        _state.update { it.copy(dirty = false) }
        return true
    }
}
