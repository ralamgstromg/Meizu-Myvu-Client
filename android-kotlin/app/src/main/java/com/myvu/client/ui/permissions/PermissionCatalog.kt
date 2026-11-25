package com.myvu.client.ui.permissions

import android.Manifest
import android.os.Build

/** Cómo se concede un permiso: diálogo del sistema, pantalla de ajustes, o la exención de batería. */
sealed interface PermissionAction {
    data class Runtime(val permissions: List<String>) : PermissionAction
    data class SettingsScreen(val action: String, val withPackage: Boolean = false) : PermissionAction
    data object BatteryExemption : PermissionAction
}

/** Cómo se comprueba que está concedido (la comprobación real necesita Context, así que la hace la pantalla). */
enum class PermissionCheck { RUNTIME, NOTIFICATION_LISTENER, ACCESSIBILITY, EXACT_ALARMS, BATTERY }

data class PermissionItem(
    val title: String,
    val purpose: String,
    val check: PermissionCheck,
    val action: PermissionAction,
    val essential: Boolean = false
) {
    val runtimePermissions: List<String> get() = (action as? PermissionAction.Runtime)?.permissions.orEmpty()
}

/** Catálogo de permisos que usa la app, filtrado por versión de Android. Nada es obligatorio de entrada. */
object PermissionCatalog {

    fun items(sdkInt: Int = Build.VERSION.SDK_INT): List<PermissionItem> = buildList {
        if (sdkInt >= Build.VERSION_CODES.S) add(
            PermissionItem(
                "Bluetooth", "Conectar las gafas y los audífonos.", PermissionCheck.RUNTIME,
                PermissionAction.Runtime(listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)), essential = true
            )
        )
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) add(
            PermissionItem(
                "Notificaciones", "Avisos de recordatorios y rutinas, y el servicio en segundo plano.", PermissionCheck.RUNTIME,
                PermissionAction.Runtime(listOf(Manifest.permission.POST_NOTIFICATIONS)), essential = true
            )
        )
        add(runtime("Micrófono", "Hablar con el agente y grabar reuniones.", Manifest.permission.RECORD_AUDIO, essential = true))
        add(runtime("Calendario", "Leer tu agenda para los resúmenes del día.", Manifest.permission.READ_CALENDAR))
        add(runtime("Contactos", "Llamar o escribir a un contacto por su nombre y avisarte de cumpleaños.", Manifest.permission.READ_CONTACTS))
        add(runtime("Llamadas", "Hacer llamadas cuando se lo pides al agente.", Manifest.permission.CALL_PHONE))
        add(runtime("SMS", "Enviar SMS directamente, sin abrir otra app.", Manifest.permission.SEND_SMS))
        add(runtime("Ubicación", "Clima local y navegación en el HUD.", Manifest.permission.ACCESS_FINE_LOCATION))
        if (sdkInt >= Build.VERSION_CODES.Q) add(runtime("Actividad física", "Resumen de salud (pasos).", Manifest.permission.ACTIVITY_RECOGNITION))
        add(
            PermissionItem(
                "Acceso a notificaciones", "Mostrar tus notificaciones en las gafas y resumir mensajes y correos sin leer.",
                PermissionCheck.NOTIFICATION_LISTENER, PermissionAction.SettingsScreen("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            )
        )
        add(
            PermissionItem(
                "MYVU Auto-Send (accesibilidad)",
                "Opcional. Permite pulsar «Enviar» en WhatsApp/Telegram por ti. Android solo lo permite con este servicio. " +
                    "Sin él, el mensaje queda escrito y te avisamos para que toques Enviar.",
                PermissionCheck.ACCESSIBILITY, PermissionAction.SettingsScreen(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
            )
        )
        if (sdkInt >= Build.VERSION_CODES.S) add(
            PermissionItem(
                "Alarmas exactas", "Que recordatorios y rutinas suenen a la hora exacta.", PermissionCheck.EXACT_ALARMS,
                PermissionAction.SettingsScreen(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, withPackage = true)
            )
        )
        add(
            PermissionItem(
                "Sin restricción de batería", "Mantener la conexión con las gafas en segundo plano.",
                PermissionCheck.BATTERY, PermissionAction.BatteryExemption
            )
        )
    }

    private fun runtime(title: String, purpose: String, permission: String, essential: Boolean = false) =
        PermissionItem(title, purpose, PermissionCheck.RUNTIME, PermissionAction.Runtime(listOf(permission)), essential)

    /** Permisos sin los cuales el agente apenas sirve: se usan para decidir si abrir el centro de permisos al primer arranque. */
    fun essentialRuntime(sdkInt: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (sdkInt >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
        if (sdkInt >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }
}
