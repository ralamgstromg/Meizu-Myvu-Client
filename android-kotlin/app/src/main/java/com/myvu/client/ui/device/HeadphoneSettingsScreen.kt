package com.myvu.client.ui.device

import androidx.compose.runtime.Composable
import com.myvu.client.ui.components.ActionRow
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

    SettingsSection("Voz y notificaciones") {
        SwitchRow("Voz del asistente", "Responde por los auriculares", s.tts) { v -> vm.edit { it.copy(tts = v) } }
        RowDivider()
        SwitchRow("Leer notificaciones en voz alta", checked = s.autoRead, onCheckedChange = vm::setAutoRead)
        RowDivider()
        NotificationModeRow(s.notificationMode, vm::setNotificationMode)
        RowDivider()
        SwitchRow("Escucha activa", "El asistente escucha sin tocar nada", s.activeListening) { v ->
            vm.edit { it.copy(activeListening = v) }
        }
    }

    SettingsSection("Pruebas") {
        ActionRow("Probar la voz", onClick = vm::sendTestVoice)
        RowDivider()
        ActionRow("Enviar notificación de prueba", onClick = vm::sendTestNotification)
    }
}
