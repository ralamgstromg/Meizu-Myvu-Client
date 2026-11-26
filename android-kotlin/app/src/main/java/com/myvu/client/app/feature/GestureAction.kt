package com.myvu.client.app.feature

/**
 * Available custom actions that can be mapped to physical temple gestures on the Meizu MYVU glasses
 * and Bluetooth headset/peripheral buttons.
 */
enum class GestureAction(
    val id: String,
    val displayName: String
) {
    NONE("none", "Ninguna"),
    LAUNCH_GEMINI("launch_gemini", "Gemini (Asistente / App)"),
    LAUNCH_GEMINI_LIVE("gemini_live", "Gemini Live (Conversación)"),
    LAUNCH_PHONE_ASSISTANT("phone_assistant", "Asistente del Teléfono (Google)"),
    LAUNCH_APP("launch_app", "Abrir Aplicación..."),
    LAUNCH_LOCAL_AI("ai_assistant", "Asistente IA de Gafas"),
    CREATE_AI_NOTE("create_ai_note", "Crear Nota de Voz con IA"),
    DAILY_BRIEFING("daily_briefing", "Resumen de mi Día (Briefing)"),
    READ_UNREAD_NOTIFICATIONS("read_unread_notifications", "Leer Notificaciones en Voz Alta"),
    MEDIA_PLAY_PAUSE("media_play_pause", "Reproducir / Pausar"),
    MEDIA_NEXT("media_next", "Siguiente Canción"),
    MEDIA_PREV("media_prev", "Canción Anterior"),
    WEATHER_SYNC("weather_sync", "Sincronizar Clima"),
    TOGGLE_MIRROR("toggle_mirror", "Alternar Notificaciones"),
    OPEN_TELEPROMPTER("open_teleprompter", "Abrir Teleprompter"),
    ZEN_MODE("zen_mode", "Modo Zen / No Molestar"),
    HUD_DASHBOARD("hud_dashboard", "Ver Dashboard / HUD de Gafas"),
    VOICE_AGENT_AURA("voice_agent_aura", "Agente de Voz Aura (STT + API)");

    companion object {
        const val APP_PREFIX = "app:"

        @JvmStatic
        fun isAppAction(id: String?): Boolean = id?.startsWith(APP_PREFIX) == true

        @JvmStatic
        fun getAppPackage(id: String?): String? = if (isAppAction(id)) id!!.removePrefix(APP_PREFIX) else null

        @JvmStatic
        fun makeAppActionId(packageName: String): String = "$APP_PREFIX$packageName"

        @JvmStatic
        fun fromId(id: String?): GestureAction {
            if (id.isNullOrBlank()) return NONE
            if (isAppAction(id)) return LAUNCH_APP
            val clean = id.trim().lowercase()
            return when (clean) {
                "none" -> NONE
                "hud_dashboard", "dashboard", "hud" -> HUD_DASHBOARD
                "voice_agent_aura", "aura", "voice_agent", "stt_api", "voice_ai_fixed" -> VOICE_AGENT_AURA
                "gemini_live", "launch_gemini_live", "live" -> LAUNCH_GEMINI_LIVE
                "launch_gemini", "gemini", "gemini_assistant" -> LAUNCH_GEMINI
                "phone_assistant", "launch_phone_assistant", "google_assistant", "assistant" -> LAUNCH_PHONE_ASSISTANT
                "launch_app", "app", "open_app" -> LAUNCH_APP
                "ai_assistant", "local_ai", "launch_local_ai", "ai" -> LAUNCH_LOCAL_AI
                "create_ai_note", "ai_note", "voice_note", "note" -> CREATE_AI_NOTE
                "daily_briefing", "briefing", "my_day", "resumen_dia" -> DAILY_BRIEFING
                "read_unread_notifications", "read_notifications", "unread_notifications" -> READ_UNREAD_NOTIFICATIONS
                "media_play_pause", "play_pause", "playpause" -> MEDIA_PLAY_PAUSE
                "media_next", "next" -> MEDIA_NEXT
                "media_prev", "media_previous", "prev", "previous" -> MEDIA_PREV
                "weather_sync", "weather" -> WEATHER_SYNC
                "toggle_mirror", "mirror" -> TOGGLE_MIRROR
                "open_teleprompter", "teleprompter" -> OPEN_TELEPROMPTER
                "zen_mode", "zen" -> ZEN_MODE
                else -> entries.firstOrNull {
                    it.id.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
                } ?: NONE
            }
        }
    }
}
