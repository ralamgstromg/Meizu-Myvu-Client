package com.myvu.client.ui.panel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.ConnectionState
import com.myvu.client.ui.ActivityLogActivity
import com.myvu.client.ui.NoteDetailActivity
import com.myvu.client.ui.NotesActivity
import com.myvu.client.ui.SettingsActivity
import com.myvu.client.ui.TrackpadActivity
import com.myvu.client.ui.chat.ChatActivity
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.NavRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SliderRow
import com.myvu.client.ui.components.SwitchRow

private val STANDBY_LABELS = listOf("Centro", "Superior", "Inferior", "Lateral")

private fun stateColor(s: ConnectionState): Color = when (s) {
    ConnectionState.READY -> Color(0xFF34C759)
    ConnectionState.FAILED -> Color(0xFFFF3B30)
    ConnectionState.IDLE -> Color(0xFF8E8E93)
    else -> Color(0xFF007AFF)
}

/** Panel de control de las gafas: conexión, ajustes rápidos, herramientas y accesos. */
@Composable
fun GlassPanelContent(vm: GlassPanelViewModel, onOpenDevices: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    fun open(cls: Class<*>, extras: Intent.() -> Unit = {}) = ctx.startActivity(Intent(ctx, cls).apply(extras))

    var notifyTitle by remember { mutableStateOf("") }
    var notifyBody by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf("") }
    var teleprompter by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf("") }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {

            // --- Estado y conexión
            SettingsSection("Conexión") {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(12.dp).background(stateColor(s.connection), CircleShape))
                    Text(PanelRules.describe(s.connection), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (PanelRules.isBusy(s.connection)) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(PanelRules.batteryLabel(s.connected, s.battery), style = MaterialTheme.typography.titleMedium)
                }
                s.glassesInfo?.let { RowDivider(); InfoRow("Gafas", it) }
                RowDivider()
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = s.mac, onValueChange = vm::setMac, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Dirección MAC (opcional)") },
                        supportingText = { Text("Vacío = búsqueda automática de las gafas") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = vm::connect, modifier = Modifier.weight(1f)) { Text("Conectar") }
                        OutlinedButton(onClick = vm::disconnect, modifier = Modifier.weight(1f)) { Text("Desconectar") }
                    }
                }
                RowDivider()
                SwitchRow("Mantener conectado en segundo plano", "Reconecta solo; desactívalo para ahorrar batería", s.masterService, vm::setMasterService)
                RowDivider()
                NavRow("Dispositivo activo", s.activeDeviceName?.let { n -> if (s.activeDeviceConnected) "$n · conectado" else n } ?: "Ninguno", onOpenDevices)
            }

            if (!s.accessibilityEnabled) {
                AccessibilityCard(ctx)
            }

            // --- Ajustes rápidos de las gafas
            SettingsSection("Ajustes rápidos") {
                SwitchRow("Wi‑Fi de las gafas", checked = s.wifi, onCheckedChange = vm::setWifi)
                RowDivider()
                SwitchRow("Modo Zen", "Silencia avisos visuales", s.zen, vm::setZen)
                RowDivider()
                SwitchRow("Detección de uso", "Apaga la pantalla al quitártelas", s.wear, vm::setWear)
                RowDivider()
                SwitchRow("Control de música en el touchpad", checked = s.musicTp, onCheckedChange = vm::setMusicTp)
                RowDivider()
                SwitchRow("Modo avión de las gafas", checked = s.air, onCheckedChange = vm::setAir)
                RowDivider()
                SwitchRow("Reflejar notificaciones del teléfono", checked = s.mirror, onCheckedChange = vm::setMirror)
                RowDivider()
                SliderRow("Posición del panel", STANDBY_LABELS.getOrElse(s.standby) { "${s.standby}" }, s.standby, 0..3, vm::setStandby)
                RowDivider()
                ActionRow("Sincronizar hora", onClick = vm::syncTime)
                RowDivider()
                ActionRow("Información del dispositivo", onClick = vm::deviceInfo)
                RowDivider()
                ActionRow("Actualizar batería", onClick = vm::refreshBattery)
            }

            // --- Herramientas
            SettingsSection("Preguntar a la IA") {
                ToolField(ask, { ask = it }, "Pregunta", "Enviar") { vm.askAi(ask) }
                InfoRow("Servicio", s.aiProvider)
            }
            SettingsSection("Notificación de prueba") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(notifyTitle, { notifyTitle = it }, label = { Text("Título") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(notifyBody, { notifyBody = it }, label = { Text("Mensaje") }, modifier = Modifier.fillMaxWidth())
                    Button(onClick = { vm.sendTestNotification(notifyTitle, notifyBody) }) { Text("Enviar") }
                }
            }
            SettingsSection("Teleprompter") {
                ToolField(teleprompter, { teleprompter = it }, "Texto a mostrar", "Mostrar") { vm.teleprompter(teleprompter) }
            }
            SettingsSection("Navegación") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(destination, { destination = it }, label = { Text("Destino (vacío = demo)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.navStart(destination) }) { Text("Iniciar") }
                        OutlinedButton(onClick = vm::navStop) { Text("Detener") }
                        OutlinedButton(onClick = vm::navNextCalibration) { Text("Calibrar") }
                    }
                }
            }

            // --- Recientes
            if (s.notes.isNotEmpty()) SettingsSection("Notas recientes") {
                s.notes.forEachIndexed { i, n ->
                    if (i > 0) RowDivider()
                    NavRow(n.title, n.detail) { open(NotesActivity::class.java) }
                }
            }
            if (s.reminders.isNotEmpty()) SettingsSection("Próximos recordatorios") {
                s.reminders.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    NavRow(r.title, r.detail) {
                        open(NotesActivity::class.java) { putExtra("EXTRA_FILTER", "REMINDERS"); putExtra("SHOW_REMINDERS", true) }
                    }
                }
            }

            // --- Accesos
            SettingsSection("Ir a") {
                NavRow("Chat con la IA") { open(ChatActivity::class.java) }
                RowDivider()
                NavRow("Notas") { open(NotesActivity::class.java) }
                RowDivider()
                NavRow("Nota de voz") { open(NotesActivity::class.java) { putExtra("AUTO_RECORD_VOICE", true) } }
                RowDivider()
                NavRow("Trackpad") { open(TrackpadActivity::class.java) }
                RowDivider()
                NavRow("Ajustes") { open(SettingsActivity::class.java) }
                RowDivider()
                NavRow("Registro de actividad") { open(ActivityLogActivity::class.java) }
            }
        }
    }
}

@Composable
private fun ToolField(value: String, onChange: (String) -> Unit, label: String, action: String, onAction: () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value, onChange, label = { Text(label) }, modifier = Modifier.fillMaxWidth())
        Button(onClick = onAction) { Text(action) }
    }
}

@Composable
private fun AccessibilityCard(ctx: Context) {
    Card(
        modifier = Modifier.padding(top = 16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("El envío automático necesita el servicio de accesibilidad", style = MaterialTheme.typography.titleSmall)
            Text("Actívalo en Ajustes de accesibilidad, o concede el permiso por ADB.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) { Toast.makeText(ctx, "No se pudo abrir Ajustes de accesibilidad", Toast.LENGTH_SHORT).show() }
                }) { Text("Activar") }
                OutlinedButton(onClick = {
                    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("MYVU ADB Command", AutoSendAccessibilityService.ADB_GRANT_COMMAND))
                    Toast.makeText(ctx, "Comando ADB copiado", Toast.LENGTH_LONG).show()
                }) { Text("Copiar comando ADB") }
            }
        }
    }
}
