package com.myvu.client.ui.device

import androidx.compose.runtime.Composable
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SwitchRow

@Composable
fun HeadphoneSettingsContent(s: HeadphoneUiState, vm: HeadphoneSettingsViewModel) {
    DeviceHeaderSection(s.name, s.mac, s.battery)

    SettingsSection("Toques") {
        ActionChoiceRow("Un toque", s.tap1) { v -> vm.edit { it.copy(tap1 = v) } }
        RowDivider()
        ActionChoiceRow("Doble toque", s.tap2) { v -> vm.edit { it.copy(tap2 = v) } }
        RowDivider()
        ActionChoiceRow("Triple toque", s.tap3) { v -> vm.edit { it.copy(tap3 = v) } }
        RowDivider()
        ActionChoiceRow("Mantener pulsado", s.longPress) { v -> vm.edit { it.copy(longPress = v) } }
    }

    SettingsSection("Voz, Gemini y notificaciones") {
        SwitchRow("Voz del asistente", "Responde por los auriculares", s.tts) { v -> vm.edit { it.copy(tts = v) } }
        RowDivider()
        SwitchRow("Leer notificaciones en voz alta", checked = s.autoRead, onCheckedChange = vm::setAutoRead)
        RowDivider()
        NotificationModeRow(s.notificationMode, vm::setNotificationMode)
        RowDivider()
        SwitchRow(
            "Escucha activa",
            "Solo hardware con wakeword DSP (ej. gafas); audífonos BT usan gestos",
            s.activeListening
        ) { v ->
            vm.edit { it.copy(activeListening = v) }
        }
        RowDivider()
        SwitchRow(
            "Micrófono Bluetooth para Gemini",
            "Enruta voz por SCO / LE Audio para hablar con el teléfono guardado",
            s.forceGeminiSco
        ) { v -> vm.edit { it.copy(forceGeminiSco = v) } }
        RowDivider()
        SwitchRow(
            "Mantener Gemini Live con pantalla apagada",
            "No corta el audio Bluetooth cuando guardas o bloqueas el celular",
            s.keepLiveAudioOnScreenOff
        ) { v -> vm.edit { it.copy(keepLiveAudioOnScreenOff = v) } }
        RowDivider()
        InfoRow(
            "Uso con celular guardado",
            "Activa Accesibilidad MYVU, Extend Unlock (Dispositivo de confianza) y Gemini en pantalla bloqueada"
        )
    }

    SettingsSection("Pruebas") {
        ActionRow("Probar la voz", onClick = vm::sendTestVoice)
        RowDivider()
        ActionRow("Enviar notificación de prueba", onClick = vm::sendTestNotification)
    }
}
