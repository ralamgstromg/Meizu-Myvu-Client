package com.myvu.client.ui.device

import androidx.compose.runtime.Composable
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.ChoiceRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SegmentedRow
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SliderRow
import com.myvu.client.ui.components.SwitchRow

private val STANDBY_LABELS = listOf("Centro", "Superior", "Inferior", "Lateral")

private fun AiResponseMode.shortLabel() = when (this) {
    AiResponseMode.VOICE_ONLY -> "Voz"
    AiResponseMode.VISUAL_ONLY -> "Pantalla"
    AiResponseMode.VOICE_AND_VISUAL -> "Ambas"
}

@Composable
fun GlassesSettingsContent(
    s: GlassesUiState,
    vm: GlassesSettingsViewModel,
    onOpenTrackpad: () -> Unit
) {
    DeviceHeaderSection(s.name, s.mac, s.battery)

    SettingsSection("Pantalla y audio") {
        SliderRow("Brillo del HUD", "Nivel ${s.brightness} (${s.brightness * 20}%)", s.brightness, 1..5, vm::setBrightness)
        RowDivider()
        SliderRow("Volumen de las gafas", "Nivel ${s.volume}", s.volume, 0..15, vm::setVolume)
        RowDivider()
        SliderRow("Posición del panel", STANDBY_LABELS.getOrElse(s.standby) { "${s.standby}" }, s.standby, 0..3, vm::setStandby)
        RowDivider()
        SliderRow("Pantalla encendida", "${s.screenOff} s", s.screenOff, 3..60, vm::setScreenOff)
        RowDivider()
        SliderRow("Duración de avisos en el HUD", "${s.notifDuration} s", s.notifDuration, 1..30, vm::setNotifDuration)
    }

    SettingsSection("Gestos del touchpad") {
        ActionChoiceRow("Un toque", s.tap) { v -> vm.edit { it.copy(tap = v) } }
        RowDivider()
        ActionChoiceRow("Doble toque", s.doubleTap) { v -> vm.edit { it.copy(doubleTap = v) } }
        RowDivider()
        ActionChoiceRow("Triple toque", s.tripleTap) { v -> vm.edit { it.copy(tripleTap = v) } }
        RowDivider()
        ActionChoiceRow("Deslizar adelante", s.swipeForward) { v -> vm.edit { it.copy(swipeForward = v) } }
        RowDivider()
        ActionChoiceRow("Deslizar atrás", s.swipeBackward) { v -> vm.edit { it.copy(swipeBackward = v) } }
        RowDivider()
        ActionChoiceRow("Mantener pulsado", s.longPress) { v -> vm.edit { it.copy(longPress = v) } }
        RowDivider()
        ChoiceRow(
            "Botón de acción", GLASSES_ACTION_BUTTON_OPTIONS.map { it.first },
            s.actionButton, { id -> GLASSES_ACTION_BUTTON_OPTIONS.first { it.first == id }.second }
        ) { v -> vm.edit { it.copy(actionButton = v) } }
        RowDivider()
        ActionRow("Probar gestos en el trackpad", onClick = onOpenTrackpad)
    }

    SettingsSection("Asistente") {
        SegmentedRow("Respuestas de la IA", AiResponseMode.entries.toList(), s.responseMode, { it.shortLabel() }) { v ->
            vm.edit { it.copy(responseMode = v) }
        }
        RowDivider()
        SwitchRow("Respuestas resumidas en el HUD", "Acorta el texto que se muestra en pantalla", s.condensedAnswers) { v ->
            vm.edit { it.copy(condensedAnswers = v) }
        }
        RowDivider()
        SwitchRow("Diálogo continuo", "Sigue escuchando después de responder", s.continuousDialogue) { v ->
            vm.edit { it.copy(continuousDialogue = v) }
        }
        RowDivider()
        SwitchRow("Activación por voz", "Despierta al asistente con la palabra clave", s.voiceWakeup) { v ->
            vm.edit { it.copy(voiceWakeup = v) }
        }
        RowDivider()
        SwitchRow(
            "Forzar audio Bluetooth (SCO / LE) para Gemini",
            "Enruta el micrófono de las gafas o auriculares al hablar con Gemini",
            s.forceGeminiSco
        ) { v ->
            vm.edit { it.copy(forceGeminiSco = v) }
        }
        RowDivider()
        SwitchRow(
            "Mantener Gemini Live con pantalla apagada",
            "No corta el audio Bluetooth si bloqueas o guardas el celular",
            s.keepLiveAudioOnScreenOff
        ) { v ->
            vm.edit { it.copy(keepLiveAudioOnScreenOff = v) }
        }
    }

    SettingsSection("Notificaciones") {
        NotificationModeRow(s.notificationMode) { v -> vm.edit { it.copy(notificationMode = v) } }
        RowDivider()
        ActionRow("Enviar notificación de prueba", onClick = vm::sendTestNotification)
    }
}
