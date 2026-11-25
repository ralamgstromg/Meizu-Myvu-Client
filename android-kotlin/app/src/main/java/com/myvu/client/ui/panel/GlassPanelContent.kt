package com.myvu.client.ui.panel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.myvu.client.core.LogBus
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.ConnectionState
import com.myvu.client.ui.GlassesSettingsActivity
import com.myvu.client.ui.TrackpadActivity
import com.myvu.client.ui.chat.ChatActivity
import com.myvu.client.ui.components.ActionBanner
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.NavRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SliderRow
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.components.SwitchRow
import kotlinx.coroutines.launch

private val STANDBY_LABELS = listOf("Centro", "Superior", "Inferior", "Lateral")

private fun stateColor(s: ConnectionState): Color = when (s) {
    ConnectionState.READY -> Color(0xFF34C759)
    ConnectionState.FAILED -> Color(0xFFFF3B30)
    ConnectionState.IDLE -> Color(0xFF8E8E93)
    else -> Color(0xFF007AFF)
}

/**
 * Panel de control limpio de las gafas: conexión, estado en tiempo real, ajustes rápidos del HUD
 * y accesos directos a herramientas (Trackpad, Pregunta rápida IA y Ajustes de gafas).
 */
@Composable
fun GlassPanelContent(vm: GlassPanelViewModel, onOpenDevices: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun open(cls: Class<*>, extras: Intent.() -> Unit = {}) = ctx.startActivity(Intent(ctx, cls).apply(extras))
    fun notify(msg: String) { scope.launch { snackbarHostState.showSnackbar(msg) } }

    var ask by remember { mutableStateOf("") }
    var showMacDialog by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {

            // --- Estado Hero y Conexión 1-Tap
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatusPill(label = PanelRules.describe(s.connection), dotColor = stateColor(s.connection), modifier = Modifier.weight(1f, fill = false))
                        if (PanelRules.isBusy(s.connection)) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            PanelRules.batteryLabel(s.connected, s.battery),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { showMacDialog = true }) {
                            Text(if (s.mac.isBlank()) "MAC auto" else "MAC")
                        }
                    }

                    s.glassesInfo?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = vm::connect, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text(if (s.connected) "Reconectar" else "Conectar")
                        }
                        OutlinedButton(onClick = vm::disconnect, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                            Text("Desconectar")
                        }
                    }
                }
            }

            val err = s.lastError
            if (err != null && !s.connected) {
                ActionBanner(
                    title = "No se pudo conectar",
                    body = err.userMessage,
                    actionLabel = "Reintentar",
                    onAction = vm::retryConnection,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }

            SettingsSection("Dispositivo y servicio") {
                NavRow("Dispositivo activo", s.activeDeviceName?.let { n -> if (s.activeDeviceConnected) "$n · conectado" else n } ?: "Ninguno", onOpenDevices)
                RowDivider()
                SwitchRow("Mantener conectado en segundo plano", "Reconecta solo; desactívalo para ahorrar batería", s.masterService, vm::setMasterService)
            }

            if (!s.accessibilityEnabled) {
                AccessibilityCard(ctx, onMessage = ::notify)
            }

            // --- Ajustes rápidos de las gafas
            SettingsSection("Controles rápidos de las gafas") {
                SwitchRow("Wi‑Fi de las gafas", checked = s.wifi, onCheckedChange = vm::setWifi)
                RowDivider()
                SwitchRow("Modo Zen", "Silencia avisos visuales", s.zen, vm::setZen)
                RowDivider()
                SwitchRow("Detección de uso", "Apaga la pantalla al quitártelas", s.wear, vm::setWear)
                RowDivider()
                SwitchRow("Control de música en touchpad", checked = s.musicTp, onCheckedChange = vm::setMusicTp)
                RowDivider()
                SwitchRow("Modo avión de las gafas", checked = s.air, onCheckedChange = vm::setAir)
                RowDivider()
                SwitchRow("Reflejar notificaciones", checked = s.mirror, onCheckedChange = vm::setMirror)
                RowDivider()
                SliderRow("Posición del panel HUD", STANDBY_LABELS.getOrElse(s.standby) { "${s.standby}" }, s.standby, 0..3, vm::setStandby)
                RowDivider()
                ActionRow("Sincronizar hora", onClick = vm::syncTime)
                RowDivider()
                ActionRow("Actualizar batería", onClick = vm::refreshBattery)
            }

            // --- Herramientas útiles para el HUD
            SettingsSection("Enviar consulta rápida al HUD") {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ask,
                        onValueChange = { ask = it },
                        label = { Text("Pregunta rápida (${s.aiProvider})") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            if (ask.isNotBlank()) {
                                vm.askAi(ask)
                                ask = ""
                            } else {
                                open(ChatActivity::class.java)
                            }
                        }) { Text(if (ask.isBlank()) "Abrir chat" else "Enviar al HUD") }
                    }
                }
            }

            SettingsSection("Accesos de control") {
                NavRow("Trackpad táctil", "Controla el cursor y gestos en las gafas") { open(TrackpadActivity::class.java) }
                RowDivider()
                NavRow("Ajustes avanzados de gafas", "Brillo, idioma y calibración") {
                    GlassesSettingsActivity.start(ctx, s.mac.ifBlank { null }, s.activeDeviceName)
                }
            }
        }
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }

    if (showMacDialog) {
        AlertDialog(
            onDismissRequest = { showMacDialog = false },
            title = { Text("Dirección MAC manual") },
            text = {
                OutlinedTextField(
                    value = s.mac,
                    onValueChange = vm::setMac,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("MAC Bluetooth (opcional)") },
                    supportingText = { Text("Déjala vacía para detección automática") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii)
                )
            },
            confirmButton = {
                TextButton(onClick = { showMacDialog = false }) { Text("Listo") }
            }
        )
    }
}

@Composable
private fun AccessibilityCard(ctx: Context, onMessage: (String) -> Unit) {
    Card(
        modifier = Modifier.padding(top = 16.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("El envío automático necesita accesibilidad", style = MaterialTheme.typography.titleSmall)
            Text("Actívalo en Ajustes de accesibilidad o concede el permiso por ADB.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (e: Exception) {
                        LogBus.warn("GlassPanelContent: no se pudo abrir accesibilidad: ${e.message}")
                        onMessage("No se pudo abrir Ajustes de accesibilidad")
                    }
                }) { Text("Activar") }
                OutlinedButton(onClick = {
                    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("MYVU ADB Command", AutoSendAccessibilityService.ADB_GRANT_COMMAND))
                    onMessage("Comando ADB copiado")
                }) { Text("Copiar ADB") }
            }
        }
    }
}
