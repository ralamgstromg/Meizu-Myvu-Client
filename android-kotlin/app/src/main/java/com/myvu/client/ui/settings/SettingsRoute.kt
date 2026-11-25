package com.myvu.client.ui.settings

/** Subpantallas de Ajustes. El orden es el del menú. */
enum class SettingsRoute(val title: String, val summary: String) {
    VOICE("Voz", "Reconocimiento y voz de respuesta"),
    SERVICES("Servicios y permisos", "Conexión en segundo plano, bloqueo y accesibilidad"),
    NOTIFICATIONS("Notificaciones y clima", "Qué se muestra en las gafas"),
    ASSISTANT("Asistente y perfil", "IA, nombre e instrucciones propias"),
    BACKUP("Respaldo y Google Drive", "Copias de seguridad y restauración"),
    APPEARANCE("Apariencia y diagnóstico", "Tema y registro de actividad")
}
