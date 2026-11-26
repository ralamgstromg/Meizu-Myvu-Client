package com.myvu.client.ui.device

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.app.feature.AiProtocol
import com.myvu.client.core.GlassesConfig
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.database.AppDatabase
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Botón de acción físico de las gafas: id guardado → etiqueta visible. */
val GLASSES_ACTION_BUTTON_OPTIONS = listOf(
    "VOICE_AI_FIXED" to "Agente IA de gafas (Aura, mantener)",
    "LAUNCH_GEMINI" to "Asistente Gemini (mantener)",
    "LAUNCH_GEMINI_LIVE" to "Gemini Live, voz continua (mantener)",
    "LAUNCH_PHONE_ASSISTANT" to "Asistente del teléfono (Google, mantener)"
)

data class GlassesUiState(
    val loaded: Boolean = false,
    val dirty: Boolean = false,
    val name: String = "Meizu MYVU AR",
    val mac: String = "",
    val battery: String = "--",
    val tap: String = "NONE",
    val doubleTap: String = "NONE",
    val tripleTap: String = "NONE",
    val swipeForward: String = "NONE",
    val swipeBackward: String = "NONE",
    val longPress: String = "NONE",
    val actionButton: String = "VOICE_AI_FIXED",
    val notificationMode: DeviceNotificationMode = DeviceNotificationMode.BOTH,
    val brightness: Int = GlassesConfig.DEFAULT_BRIGHTNESS,
    val volume: Int = 8,
    val standby: Int = 0,
    val screenOff: Int = 15,
    val notifDuration: Int = 5,
    val responseMode: AiResponseMode = AiResponseMode.VOICE_AND_VISUAL,
    val condensedAnswers: Boolean = false,
    val continuousDialogue: Boolean = false,
    val voiceWakeup: Boolean = false,
    val forceGeminiSco: Boolean = false,
    val keepLiveAudioOnScreenOff: Boolean = true
)

/**
 * Lógica de la pantalla de ajustes de las gafas. Los deslizadores de pantalla/audio se aplican en vivo
 * (como antes) y todo lo demás se persiste con [save].
 */
class GlassesSettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(GlassesUiState())
    val state: StateFlow<GlassesUiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var targetMac: String = ""
    private var currentDevice: BluetoothDeviceEntity? = null
    private val ctx get() = getApplication<Application>()

    /** Edición del usuario: marca la pantalla como modificada. */
    fun edit(transform: (GlassesUiState) -> GlassesUiState) = _state.update { transform(it).copy(dirty = true) }

    // Deslizadores: se envían a las gafas mientras se arrastran.
    fun setBrightness(v: Int) { edit { it.copy(brightness = v.coerceIn(1, 5)) }; GlassesConfig.setBrightness(ctx, v.coerceIn(1, 5)) }
    fun setVolume(v: Int) { edit { it.copy(volume = v.coerceIn(0, 15)) }; GlassesConfig.setVolume(ctx, v.coerceIn(0, 15)) }
    fun setStandby(v: Int) { edit { it.copy(standby = v.coerceIn(0, 3)) }; GlassesConfig.setStandbyPosition(ctx, v.coerceIn(0, 3)) }
    fun setScreenOff(v: Int) { edit { it.copy(screenOff = v.coerceIn(3, 60)) }; GlassesConfig.setScreenOffTime(ctx, v.coerceIn(3, 60)) }
    fun setNotifDuration(v: Int) { edit { it.copy(notifDuration = v.coerceIn(1, 30)) }; GlassesConfig.setNotificationDuration(ctx, v.coerceIn(1, 30)) }

    /** Resolución del dispositivo: extra MAC → MAC configurada → conectado → primero que parezca gafas. */
    suspend fun load(extraMac: String?, extraName: String?) {
        targetMac = extraMac.orEmpty()
        val placeholder = BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC
        val dao = AppDatabase.getInstance(ctx).bluetoothDeviceDao()
        val dev = withContext(Dispatchers.IO) {
            val all = dao.getAllDevices()
            val byMac = if (targetMac.isNotBlank() && !targetMac.equals(placeholder, ignoreCase = true)) {
                dao.getDevice(targetMac)
            } else {
                null
            }
            byMac ?: run {
                val configured = Prefs.targetMac(ctx).takeUnless { it.equals(placeholder, ignoreCase = true) }.orEmpty()
                if (configured.isNotBlank()) dao.getDevice(configured) else null
            } ?: dao.getConnectedDeviceByType(BluetoothDeviceType.SMART_GLASSES.name)
              ?: all.find {
                  (it.deviceType == BluetoothDeviceType.SMART_GLASSES.name ||
                      it.name.contains("MYVU", ignoreCase = true) ||
                      it.name.contains("Glasses", ignoreCase = true)) &&
                      !it.macAddress.equals(placeholder, ignoreCase = true)
              }
              ?: all.find {
                  it.deviceType == BluetoothDeviceType.SMART_GLASSES.name ||
                      it.name.contains("MYVU", ignoreCase = true) ||
                      it.name.contains("Glasses", ignoreCase = true)
              }
        }
        currentDevice = dev

        val connBattery = MyvuService.activeConnection()?.glassesInfo()?.battery?.takeIf { it in 0..100 }
        val battery = (dev?.batteryLevel?.takeIf { it in 0..100 } ?: connBattery)?.let { "$it%" } ?: "--"

        val name: String
        val mac: String
        if (dev != null) {
            targetMac = dev.macAddress
            name = dev.name
            mac = dev.macAddress
        } else {
            Prefs.targetMac(ctx).takeUnless { it.equals(placeholder, ignoreCase = true) }
                .orEmpty()
                .ifBlank { targetMac }
                .let { if (it.isNotBlank()) targetMac = it }
            name = extraName ?: "Meizu MYVU AR"
            mac = targetMac
        }

        _state.value = GlassesUiState(
            loaded = true,
            name = name,
            mac = mac,
            battery = battery,
            tap = CommonDeviceActions.normalize(dev?.tap1Action ?: Prefs.touchpadTapAction(ctx)),
            doubleTap = CommonDeviceActions.normalize(dev?.tap2Action ?: Prefs.touchpadDoubleTapAction(ctx)),
            tripleTap = CommonDeviceActions.normalize(dev?.tap3Action ?: Prefs.touchpadTripleTapAction(ctx)),
            swipeForward = CommonDeviceActions.normalize(dev?.swipeForwardAction ?: Prefs.touchpadSwipeForwardAction(ctx)),
            swipeBackward = CommonDeviceActions.normalize(dev?.swipeBackwardAction ?: Prefs.touchpadSwipeBackwardAction(ctx)),
            longPress = CommonDeviceActions.normalize(dev?.longPressAction ?: Prefs.touchpadLongPressAction(ctx)),
            actionButton = (dev?.actionButtonAction ?: Prefs.glassesActionButtonAction(ctx))
                .takeIf { id -> GLASSES_ACTION_BUTTON_OPTIONS.any { it.first == id } } ?: "VOICE_AI_FIXED",
            notificationMode = DeviceNotificationMode.fromId(dev?.notificationMode ?: DeviceNotificationMode.BOTH.name),
            brightness = dev?.hudBrightness?.let { (it / 20).coerceIn(1, 5) } ?: GlassesConfig.getBrightness(ctx),
            volume = GlassesConfig.getVolume(ctx).coerceIn(0, 15),
            standby = GlassesConfig.getStandbyPosition(ctx).coerceIn(0, 3),
            screenOff = GlassesConfig.getScreenOffTime(ctx).coerceIn(3, 60),
            notifDuration = GlassesConfig.getNotificationDuration(ctx).coerceIn(1, 30),
            responseMode = AiResponseMode.fromId(Prefs.aiResponseMode(ctx)),
            condensedAnswers = Prefs.hudCondensedAnswers(ctx),
            continuousDialogue = dev?.activeListeningEnabled ?: false,
            voiceWakeup = Prefs.voiceWakeupEnabled(ctx),
            forceGeminiSco = Prefs.isGeminiForceScoEnabled(ctx),
            keepLiveAudioOnScreenOff = Prefs.isGeminiKeepLiveAudioOnScreenOff(ctx)
        )
    }

    fun sendTestNotification() {
        val s = _state.value
        _messages.tryEmit(
            DeviceNotificationTester.run(
                ctx, s.notificationMode,
                hudTitle = "Prueba Gafas AR",
                hudBody = "Notificación visual en pantalla HUD activa.",
                speech = "Notificación de prueba en tus gafas inteligentes: pantalla HUD y audio configurados.",
                audioIcon = "🔊"
            )
        )
    }

    /** Persiste todo. No hace nada hasta que [load] terminó, para no guardar valores por defecto sobre los reales. */
    suspend fun save(): Boolean {
        val s = _state.value
        if (!s.loaded) return false

        GlassesConfig.setBrightness(ctx, s.brightness)
        GlassesConfig.setVolume(ctx, s.volume)
        GlassesConfig.setStandbyPosition(ctx, s.standby)
        GlassesConfig.setScreenOffTime(ctx, s.screenOff)
        GlassesConfig.setNotificationDuration(ctx, s.notifDuration)

        Prefs.setAiResponseMode(ctx, s.responseMode.id)
        Prefs.setHudCondensedAnswers(ctx, s.condensedAnswers)
        Prefs.setContinuousDialogueEnabled(ctx, s.continuousDialogue)
        Prefs.setVoiceWakeupEnabled(ctx, s.voiceWakeup)
        Prefs.setGeminiForceScoEnabled(ctx, s.forceGeminiSco)
        Prefs.setGeminiKeepLiveAudioOnScreenOff(ctx, s.keepLiveAudioOnScreenOff)

        try {
            val conn = MyvuService.activeConnection()
            conn?.setMusicTpControl(Prefs.musicTouchPanelEnabled(ctx))
            conn?.sendAction(
                AiProtocol.assistantConfig(lowPowerWakeupEnabled = s.voiceWakeup, continuousDialogueEnabled = s.continuousDialogue),
                AiProtocol.PKG,
                AiProtocol.PKG
            )
        } catch (e: Exception) {
            LogBus.warn("GlassesSettings: no se pudo enviar la configuración del asistente: ${e.message}")
        }

        val placeholder = BluetoothDeviceManager.PLACEHOLDER_GLASSES_MAC
        val dao = AppDatabase.getInstance(ctx).bluetoothDeviceDao()
        val existingReal = withContext(Dispatchers.IO) {
            val candidates = listOf(targetMac, Prefs.targetMac(ctx), currentDevice?.macAddress.orEmpty())
                .map { it.trim() }
                .filter { it.isNotBlank() && !it.equals(placeholder, ignoreCase = true) }
                .distinct()
            candidates.firstNotNullOfOrNull { dao.getDevice(it) }
                ?: dao.getConnectedDeviceByType(BluetoothDeviceType.SMART_GLASSES.name)
                ?: dao.getAllDevices().find {
                    (it.deviceType == BluetoothDeviceType.SMART_GLASSES.name || it.name.contains("MYVU", ignoreCase = true)) &&
                        !it.macAddress.equals(placeholder, ignoreCase = true)
                }
        }
        val resolvedMac = existingReal?.macAddress
            ?: targetMac.takeIf { it.isNotBlank() && !it.equals(placeholder, ignoreCase = true) }
            ?: Prefs.targetMac(ctx).takeIf { it.isNotBlank() && !it.equals(placeholder, ignoreCase = true) }
            ?: placeholder
        targetMac = resolvedMac
        if (!resolvedMac.equals(placeholder, ignoreCase = true)) {
            Prefs.setTargetMac(ctx, resolvedMac)
        }

        val displayName = s.name.ifBlank { "Meizu MYVU AR" }
        val base = existingReal ?: withContext(Dispatchers.IO) { dao.getDevice(resolvedMac) } ?: currentDevice
        if (base != null && base.name != displayName) {
            withContext(Dispatchers.IO) { dao.insertOrUpdate(base.copy(name = displayName)) }
        }

        BluetoothDeviceManager.getInstance(ctx).updateGlassesGestures(
            mac = resolvedMac,
            tap = s.tap,
            doubleTap = s.doubleTap,
            tripleTap = s.tripleTap,
            swipeForward = s.swipeForward,
            swipeBackward = s.swipeBackward,
            longPress = s.longPress,
            actionButton = s.actionButton,
            hudBrightness = s.brightness * 20,
            notificationMode = s.notificationMode.id,
            activeListening = s.continuousDialogue
        )
        currentDevice = withContext(Dispatchers.IO) { dao.getDevice(resolvedMac) }
        _state.update { it.copy(mac = resolvedMac, dirty = false) }
        return true
    }
}
