package com.myvu.client.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.ai.SttProvider
import com.myvu.client.ai.TtsProvider
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.ServiceKeepAliveHelper
import com.myvu.client.core.TotalDisconnectHelper
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.MyvuService
import com.myvu.client.ui.ActivityLogActivity
import com.myvu.client.ui.AiSettingsActivity
import com.myvu.client.ui.NotificationAppsActivity
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.NavRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SegmentedRow
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SliderRow
import com.myvu.client.ui.components.SwitchRow

/** Campo de texto de ajustes que se guarda al escribir. `secret` oculta el contenido (claves). */
@Composable
private fun PrefTextField(label: String, value: String, secret: Boolean = false, hint: String? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        supportingText = hint?.let { { Text(it) } },
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth()
    )
}

// ------------------------------------------------------------------ Voz

@Composable
fun VoicePage() {
    val ctx = LocalContext.current
    val locale = remember { Prefs.userLocale(ctx) }
    var useAndroidStt by remember { mutableStateOf(Prefs.useAndroidStt(ctx)) }
    var stt by remember { mutableStateOf(SttProvider.fromId(Prefs.sttProvider(ctx)).takeUnless { it.isNative } ?: SttProvider.GROQ) }
    var tts by remember { mutableStateOf(TtsProvider.fromId(Prefs.ttsProvider(ctx))) }
    // x20 para trabajar con enteros: 10..40 = 0,50x..2,00x en pasos de 0,05.
    var rate by remember { mutableIntStateOf(Math.round(Prefs.ttsSpeechRate(ctx) * 20f).coerceIn(10, 40)) }

    SettingsSection("Reconocimiento de voz") {
        SwitchRow("Usar el reconocimiento de Android", "Más rápido y sin claves; usa el servicio de Google del teléfono", useAndroidStt) {
            useAndroidStt = it; Prefs.setUseAndroidStt(ctx, it)
        }
        RowDivider()
        SegmentedRow("Servicio alternativo", listOf(SttProvider.GROQ, SttProvider.LOCAL, SttProvider.WHISPER_CPP), stt, { sttLabel(it) }) {
            stt = it; Prefs.setSttProvider(ctx, it.id)
        }
        RowDivider()
        // Los campos se reinician al cambiar de proveedor: cada uno guarda su propia clave, endpoint y modelo.
        key(stt) {
            var apiKey by remember { mutableStateOf(Prefs.sttApiKey(ctx, stt.id)) }
            var endpoint by remember { mutableStateOf(Prefs.sttEndpoint(ctx, stt.id)) }
            var model by remember { mutableStateOf(Prefs.sttModel(ctx, stt.id)) }
            val local = stt == SttProvider.LOCAL || stt == SttProvider.WHISPER_CPP
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrefTextField(
                    if (local) "Token (opcional)" else "Clave de API de ${stt.label}", apiKey, secret = true,
                    hint = if (local) "Solo si tu servidor local pide un token Bearer" else "Gratis en console.groq.com"
                ) { apiKey = it; Prefs.setSttApiKey(ctx, stt.id, it) }
                if (local) PrefTextField("Endpoint", endpoint, hint = "Por defecto: ${stt.defaultEndpoint}") { endpoint = it; Prefs.setSttEndpoint(ctx, stt.id, it.trim()) }
                PrefTextField("Modelo", model, hint = if (stt == SttProvider.WHISPER_CPP) "Opcional: se usa el modelo cargado en el servidor" else "Vacío = ${stt.defaultModel}") {
                    model = it; Prefs.setSttModel(ctx, stt.id, it.trim())
                }
            }
        }
    }

    SettingsSection("Voz de respuesta") {
        SegmentedRow("Origen de la voz", TtsProvider.entries.toList(), tts, { if (it == TtsProvider.SYSTEM) "Del teléfono" else "Servidor HTTP" }) {
            tts = it; Prefs.setTtsProvider(ctx, it.id)
        }
        if (tts == TtsProvider.HTTP) {
            RowDivider()
            var endpoint by remember { mutableStateOf(Prefs.ttsEndpoint(ctx)) }
            var key by remember { mutableStateOf(Prefs.ttsApiKey(ctx)) }
            var model by remember { mutableStateOf(Prefs.ttsModel(ctx)) }
            var voice by remember { mutableStateOf(Prefs.ttsVoice(ctx)) }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrefTextField("Endpoint", endpoint) { endpoint = it; Prefs.setTtsEndpoint(ctx, it.trim()) }
                PrefTextField("Clave de API", key, secret = true) { key = it; Prefs.setTtsApiKey(ctx, it) }
                PrefTextField("Modelo", model) { model = it; Prefs.setTtsModel(ctx, it.trim()) }
                PrefTextField("Voz", voice) { voice = it; Prefs.setTtsVoice(ctx, it.trim()) }
            }
        }
        RowDivider()
        SliderRow("Velocidad de la voz", String.format(locale, "%.2fx", rate / 20f), rate, 10..40) {
            rate = it; Prefs.setTtsSpeechRate(ctx, it / 20f)
        }
    }
}

private fun sttLabel(p: SttProvider) = when (p) {
    SttProvider.GROQ -> "Groq"
    SttProvider.LOCAL -> "Local"
    SttProvider.WHISPER_CPP -> "Whisper.cpp"
    SttProvider.ANDROID -> "Android"
}

// ------------------------------------------------------------------ Servicios y permisos

@Composable
fun ServicesPage(onOpenActivity: (Class<*>) -> Unit) {
    val ctx = LocalContext.current
    var master by remember { mutableStateOf(Prefs.autoReconnectEnabled(ctx)) }
    var overlay by remember { mutableStateOf(LockScreenHelper.canDrawOverlays(ctx)) }
    var battery by remember { mutableStateOf(ServiceKeepAliveHelper.isBatteryOptimizationIgnored(ctx)) }
    var accessibility by remember { mutableStateOf(AutoSendAccessibilityService.isAccessibilityServiceEnabled(ctx)) }
    var reLock by remember { mutableIntStateOf((Prefs.screenReLockTimeoutSeconds(ctx) / 15).coerceIn(1, 20)) }

    // Los permisos especiales se conceden fuera de la app: se vuelven a leer al regresar.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        master = Prefs.autoReconnectEnabled(ctx)
        overlay = LockScreenHelper.canDrawOverlays(ctx)
        battery = ServiceKeepAliveHelper.isBatteryOptimizationIgnored(ctx)
        accessibility = AutoSendAccessibilityService.isAccessibilityServiceEnabled(ctx)
    }

    SettingsSection("Conexión en segundo plano") {
        SwitchRow("Mantener conectado", "Reconecta las gafas solo. Desactívalo para ahorrar batería.", master) { on ->
            if (on) {
                LogBus.log("Ajustes: activando servicios en segundo plano")
                Prefs.setAutoReconnectEnabled(ctx, true)
                val startIntent = Intent(ctx, MyvuService::class.java)
                    .setAction(MyvuService.ACTION_START)
                    .putExtra(MyvuService.EXTRA_USER_INITIATED, true)
                ctx.startForegroundService(startIntent)
                master = true
                Toast.makeText(ctx, "Servicios en segundo plano activados", Toast.LENGTH_SHORT).show()
            } else {
                TotalDisconnectHelper.performTotalDisconnect(ctx) { master = false }
            }
        }
        RowDivider()
        ActionRow("Desconectar todo", "Detiene el servicio y la reconexión automática") {
            TotalDisconnectHelper.performTotalDisconnect(ctx) { master = false }
        }
    }

    SettingsSection("Pantalla bloqueada") {
        InfoRow("Mostrar sobre otras apps", if (overlay) "Concedido ✅" else "Pendiente")
        RowDivider()
        InfoRow("Sin restricción de batería", if (battery) "Activa ✅" else "Pendiente")
        if (!overlay || !battery) {
            RowDivider()
            ActionRow("Conceder lo que falta") {
                if (!overlay) LockScreenHelper.requestOverlayPermission(ctx)
                else (ctx as? android.app.Activity)?.let { ServiceKeepAliveHelper.requestIgnoreBatteryOptimization(it) }
            }
        }
        RowDivider()
        SliderRow("Volver a bloquear tras", relockLabel(reLock * 15), reLock, 1..20) {
            reLock = it; Prefs.setScreenReLockTimeoutSeconds(ctx, it * 15)
        }
    }

    SettingsSection("Envío automático (accesibilidad)") {
        InfoRow("Estado", if (accessibility) "Activo" else "Inactivo")
        RowDivider()
        ActionRow("Abrir ajustes de accesibilidad") {
            try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) {
                LogBus.warn("SettingsPages: Could not open accessibility settings: ${e.message}")
                Toast.makeText(ctx, "No se pudo abrir Ajustes de accesibilidad", Toast.LENGTH_SHORT).show()
            }
        }
        RowDivider()
        ActionRow("Copiar comando ADB", "Para conceder el permiso sin pasar por los ajustes") {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("MYVU ADB Command", AutoSendAccessibilityService.ADB_GRANT_COMMAND))
            Toast.makeText(ctx, "Comando ADB copiado", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun relockLabel(sec: Int): String =
    if (sec % 60 == 0) "$sec s (${sec / 60} min)" else "$sec s"

// ------------------------------------------------------------------ Notificaciones y clima

@Composable
fun NotificationsPage(onOpenActivity: (Class<*>) -> Unit) {
    val ctx = LocalContext.current
    var mirror by remember { mutableStateOf(Prefs.mirrorEnabled(ctx)) }
    var apps by remember { mutableIntStateOf(Prefs.allowedPackages(ctx).size) }
    var words by remember { mutableIntStateOf((Prefs.notificationMaxWords(ctx) / 5).coerceIn(1, 20)) }
    var duck by remember { mutableStateOf(Prefs.notifDuckEnabled(ctx)) }
    var boost by remember { mutableStateOf(Prefs.notifBoostEnabled(ctx)) }
    var boostPct by remember { mutableIntStateOf((Prefs.notifBoostPercent(ctx) / 5).coerceIn(2, 20)) }
    var weather by remember { mutableStateOf(Prefs.weatherEnabled(ctx)) }
    var place by remember { mutableStateOf(Prefs.weatherPlace(ctx)) }
    var interval by remember { mutableIntStateOf((Prefs.weatherIntervalMinutes(ctx) / 15).coerceIn(1, 12)) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { apps = Prefs.allowedPackages(ctx).size }

    SettingsSection("Notificaciones en las gafas") {
        SwitchRow("Reflejar notificaciones del teléfono", checked = mirror) { mirror = it; Prefs.setMirrorEnabled(ctx, it) }
        RowDivider()
        NavRow("Apps que avisan", if (apps == 0) "Ninguna seleccionada" else "$apps seleccionadas") { onOpenActivity(NotificationAppsActivity::class.java) }
        RowDivider()
        SliderRow("Resumir a", "${words * 5} palabras", words, 1..20) { words = it; Prefs.setNotificationMaxWords(ctx, it * 5) }
    }

    SettingsSection("Voz de las notificaciones") {
        SwitchRow("Bajar el volumen de otro audio mientras habla", checked = duck) { duck = it; Prefs.setNotifDuckEnabled(ctx, it) }
        RowDivider()
        SwitchRow("Subir el volumen de la voz", checked = boost) { boost = it; Prefs.setNotifBoostEnabled(ctx, it) }
        if (boost) {
            RowDivider()
            SliderRow("Volumen de la voz", "${boostPct * 5}% del máximo", boostPct, 2..20) { boostPct = it; Prefs.setNotifBoostPercent(ctx, it * 5) }
        }
    }

    SettingsSection("Clima") {
        SwitchRow("Mostrar el clima en las gafas", checked = weather) {
            weather = it; Prefs.setWeatherEnabled(ctx, it)
            if (it) syncWeather(ctx, announce = false)
        }
        RowDivider()
        Column(Modifier.padding(16.dp)) { PrefTextField("Ciudad", place) { place = it; Prefs.setWeatherPlace(ctx, it) } }
        RowDivider()
        SliderRow("Actualizar cada", "${interval * 15} min", interval, 1..12) { interval = it; Prefs.setWeatherIntervalMinutes(ctx, it * 15) }
        RowDivider()
        ActionRow("Actualizar ahora") { syncWeather(ctx, announce = true) }
    }
}

private fun syncWeather(ctx: Context, announce: Boolean) {
    val conn = MyvuService.activeConnection()
    if (conn == null) {
        if (announce) Toast.makeText(ctx, "Conecta primero las gafas", Toast.LENGTH_SHORT).show()
        return
    }
    conn.syncWeatherNow()
    if (announce) Toast.makeText(ctx, "Actualizando el clima…", Toast.LENGTH_SHORT).show()
}

// ------------------------------------------------------------------ Asistente y perfil

@Composable
fun AssistantPage(vm: ProfileViewModel, onOpenActivity: (Class<*>) -> Unit) {
    val s by vm.state.collectAsState()
    SettingsSection("Asistente") {
        NavRow("Asistente de IA", "Servicio, personalidad y acciones automáticas") { onOpenActivity(AiSettingsActivity::class.java) }
    }
    SettingsSection("Sobre ti") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("La IA usa esto para responder mejor. Se queda en este teléfono.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            OutlinedTextField(s.name, { v -> vm.edit { it.copy(name = v) } }, label = { Text("Nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = s.loaded)
            OutlinedTextField(s.interests, { v -> vm.edit { it.copy(interests = v) } }, label = { Text("Intereses") }, modifier = Modifier.fillMaxWidth(), enabled = s.loaded)
            OutlinedTextField(s.instructions, { v -> vm.edit { it.copy(instructions = v) } }, label = { Text("Instrucciones propias") }, modifier = Modifier.fillMaxWidth(), minLines = 3, enabled = s.loaded)
            Button(onClick = vm::save, enabled = s.loaded) { Text(if (s.saved) "Guardado ✓" else "Guardar perfil") }
        }
    }
}

// ------------------------------------------------------------------ Apariencia y diagnóstico

@Composable
fun AppearancePage(onOpenActivity: (Class<*>) -> Unit) {
    val ctx = LocalContext.current
    var theme by remember { mutableStateOf(Prefs.themeMode(ctx)) }
    var logging by remember { mutableStateOf(Prefs.loggingEnabled(ctx)) }
    val modes = listOf(Prefs.THEME_MODE_SYSTEM, Prefs.THEME_MODE_LIGHT, Prefs.THEME_MODE_DARK)

    SettingsSection("Apariencia") {
        SegmentedRow("Tema", modes, theme, { when (it) { Prefs.THEME_MODE_LIGHT -> "Claro"; Prefs.THEME_MODE_DARK -> "Oscuro"; else -> "Sistema" } }) {
            theme = it
            // Cambia el modo nocturno de AppCompat: la pantalla se recrea sola con el tema nuevo.
            Prefs.setThemeMode(ctx, it)
        }
    }
    SettingsSection("Diagnóstico") {
        SwitchRow("Registrar actividad", "Guarda eventos para diagnosticar problemas", logging) { logging = it; Prefs.setLoggingEnabled(ctx, it) }
        RowDivider()
        NavRow("Ver registro de actividad") { onOpenActivity(ActivityLogActivity::class.java) }
    }
}
