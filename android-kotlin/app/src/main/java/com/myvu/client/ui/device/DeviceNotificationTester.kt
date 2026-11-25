package com.myvu.client.ui.device

import android.content.Context
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.service.MyvuService

/**
 * Notificación de prueba según el modo elegido: HUD si hay gafas conectadas, voz (TTS) si el modo la incluye.
 * Devuelve el mensaje para mostrar al usuario. Compartido por Gafas y Audífonos.
 */
internal object DeviceNotificationTester {

    fun run(context: Context, mode: DeviceNotificationMode, hudTitle: String, hudBody: String, speech: String, audioIcon: String): String {
        var hud = false
        var audio = false
        if (mode.isVisualNotificationEnabled()) {
            val connection = MyvuService.activeConnection()
            if (connection != null) {
                connection.sendTestNotification(hudTitle, hudBody)
                hud = true
            }
        }
        if (mode.isAudioNotificationEnabled()) {
            TextToSpeechHelper.init(context)
            TextToSpeechHelper.speak(speech, context = context)
            audio = true
        }
        return when {
            hud && audio -> "👓 Enviada al HUD y $audioIcon por voz"
            hud -> "👓 Notificación enviada al visor HUD"
            audio -> "$audioIcon Notificación reproducida por voz"
            mode == DeviceNotificationMode.NONE -> "Las notificaciones están desactivadas en este modo"
            else -> "⚠️ Gafas no conectadas: no se puede mostrar en el HUD"
        }
    }
}
