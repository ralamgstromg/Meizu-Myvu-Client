package com.myvu.client.ui.devices

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.R
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.ui.ConnectActivity
import com.myvu.client.ui.GlassesSettingsActivity
import com.myvu.client.ui.HeadphoneSettingsActivity
import com.myvu.client.ui.components.ActionBanner
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Lista unificada de dispositivos Bluetooth con Hero Card del dispositivo principal/activo,
 * acciones rápidas 1-tap, búsqueda BLE/clásica y menú vectorial accesible.
 */
@Composable
fun DevicesContent(vm: DevicesViewModel, onNavigate: () -> Unit = {}, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val rows by vm.rows.collectAsState()
    val hero by vm.heroDevice.collectAsState()
    val status by vm.status.collectAsState()
    val scanning by vm.scanning.collectAsState()
    var confirmForget by remember { mutableStateOf<BluetoothDeviceEntity?>(null) }
    var confirmDisconnect by remember { mutableStateOf<BluetoothDeviceEntity?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refreshStatus() }
    val enableBtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refreshStatus() }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.refreshStatus() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopScanIfRunning() }
    LaunchedEffect(Unit) { vm.messages.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }

    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                val previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_NONE)
                vm.onBondResult(
                    bonded = state == BluetoothDevice.BOND_BONDED,
                    failedWhileBonding = state == BluetoothDevice.BOND_NONE && previous == BluetoothDevice.BOND_BONDING
                )
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { ctx.unregisterReceiver(receiver) } }
    }

    fun open(intent: Intent) { ctx.startActivity(intent); onNavigate() }
    fun configure(d: BluetoothDeviceEntity) {
        when (DeviceRules.configureTarget(DeviceRules.typeOf(d))) {
            ConfigureTarget.GLASSES -> { GlassesSettingsActivity.start(ctx, d.macAddress, d.name); onNavigate() }
            ConfigureTarget.HEADPHONES -> { HeadphoneSettingsActivity.start(ctx, d.macAddress); onNavigate() }
            ConfigureTarget.NONE -> Toast.makeText(ctx, "Este dispositivo no tiene ajustes propios", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!status.ready) {
            item(key = "status") {
                ActionBanner(
                    title = "Bluetooth requerido",
                    body = if (status.missingPermissions.isNotEmpty()) {
                        "Faltan permisos de Bluetooth para buscar y conectar dispositivos."
                    } else {
                        "Bluetooth está apagado en este teléfono."
                    },
                    actionLabel = if (status.missingPermissions.isNotEmpty()) "Conceder permisos" else "Encender Bluetooth",
                    onAction = {
                        if (status.missingPermissions.isNotEmpty()) permissionLauncher.launch(status.missingPermissions.toTypedArray())
                        else enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    },
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        hero?.let { active ->
            item(key = "hero") {
                ActiveDeviceHeroCard(
                    device = active,
                    onToggleConnection = {
                        if (active.isConnected) {
                            if (DeviceRules.disconnectNeedsConfirm(DeviceRules.typeOf(active))) confirmDisconnect = active else vm.disconnect(active)
                        } else {
                            vm.connect(active)
                        }
                    },
                    onOpenPanel = { open(Intent(ctx, ConnectActivity::class.java)) },
                    onConfigure = { configure(active) }
                )
            }
        }

        if (scanning) {
            item(key = "scan_progress") {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }

        items(rows, key = { rowKey(it) }) { row ->
            when (row) {
                is DeviceRow.Header -> Text(
                    row.title.uppercase(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp, start = 4.dp)
                )
                is DeviceRow.Empty -> Text(
                    row.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(4.dp)
                )
                is DeviceRow.Paired -> DeviceCard(
                    device = row.device,
                    subtitle = DeviceRules.subtitle(row.device),
                    actionLabel = if (row.device.isConnected) "Desconectar" else "Conectar",
                    onAction = {
                        val d = row.device
                        if (d.isConnected) {
                            if (DeviceRules.disconnectNeedsConfirm(DeviceRules.typeOf(d))) confirmDisconnect = d else vm.disconnect(d)
                        } else vm.connect(d)
                    },
                    menu = {
                        val d = row.device
                        val type = DeviceRules.typeOf(d)
                        MenuItem("Configurar") { configure(d) }
                        MenuItem("Usar como principal") { vm.makePrimary(d) }
                        if (type == BluetoothDeviceType.SMART_GLASSES) MenuItem("Panel HUD de gafas") { open(Intent(ctx, ConnectActivity::class.java)) }
                        MenuItem("Olvidar") { confirmForget = d }
                    }
                )
                is DeviceRow.Nearby -> DeviceCard(
                    device = row.device,
                    subtitle = "Toca para emparejar",
                    actionLabel = "Emparejar",
                    onAction = { vm.pair(row.device) },
                    menu = null
                )
            }
        }

        item(key = "actions") {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::toggleScan, enabled = status.ready, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(if (scanning) "Detener búsqueda" else "Buscar dispositivos cercanos")
                }
                OutlinedButton(onClick = { vm.disconnectAll(); onNavigate() }, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Desconectar todo y pausar servicio")
                }
            }
        }
    }

    confirmForget?.let { d ->
        ConfirmDialog("Olvidar ${d.name}", "Se quitará el emparejamiento con este dispositivo.", "Olvidar",
            onConfirm = { vm.forget(d); confirmForget = null }, onDismiss = { confirmForget = null })
    }
    confirmDisconnect?.let { d ->
        ConfirmDialog("Desconectar ${d.name}", "Las gafas MYVU usan el servicio de la app: se detiene también la reconexión automática.", "Desconectar",
            onConfirm = { vm.disconnect(d); confirmDisconnect = null }, onDismiss = { confirmDisconnect = null })
    }
}

@Composable
private fun ActiveDeviceHeroCard(
    device: BluetoothDeviceEntity,
    onToggleConnection: () -> Unit,
    onOpenPanel: () -> Unit,
    onConfigure: () -> Unit
) {
    val type = DeviceRules.typeOf(device)
    val icon = when (type) {
        BluetoothDeviceType.SMART_GLASSES -> R.drawable.ic_glasses
        BluetoothDeviceType.HEADPHONES -> R.drawable.ic_headphones
        BluetoothDeviceType.GENERIC -> R.drawable.ic_bluetooth_device
    }
    val semColors = MyvuTheme.colors

    Card(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(38.dp))
                Column(Modifier.weight(1f)) {
                    Text(device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(device.macAddress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusPill(
                    label = if (device.isConnected) "Conectado" else "En espera",
                    dotColor = if (device.isConnected) semColors.success else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(DeviceRules.subtitle(device), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onToggleConnection, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                    Text(if (device.isConnected) "Desconectar" else "Conectar")
                }
                if (type == BluetoothDeviceType.SMART_GLASSES) {
                    OutlinedButton(onClick = onOpenPanel, shape = RoundedCornerShape(12.dp)) { Text("Panel HUD") }
                }
                if (DeviceRules.configureTarget(type) != ConfigureTarget.NONE) {
                    OutlinedButton(onClick = onConfigure, shape = RoundedCornerShape(12.dp)) { Text("Ajustes") }
                }
            }
        }
    }
}

private fun rowKey(row: DeviceRow): String = when (row) {
    is DeviceRow.Header -> "h:${row.title}"
    is DeviceRow.Empty -> "e:${row.text}"
    is DeviceRow.Paired -> "p:${row.device.macAddress}"
    is DeviceRow.Nearby -> "n:${row.device.macAddress}"
}

private class MenuScope(val onClose: () -> Unit)

@Composable
private fun MenuScope.MenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = { onClose(); onClick() })
}

@Composable
private fun DeviceCard(
    device: BluetoothDeviceEntity,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
    menu: (@Composable MenuScope.() -> Unit)?
) {
    var menuOpen by remember { mutableStateOf(false) }
    val icon = when (DeviceRules.typeOf(device)) {
        BluetoothDeviceType.SMART_GLASSES -> R.drawable.ic_glasses
        BluetoothDeviceType.HEADPHONES -> R.drawable.ic_headphones
        BluetoothDeviceType.GENERIC -> R.drawable.ic_bluetooth_device
    }
    val semColors = MyvuTheme.colors

    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onAction).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(30.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(device.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    if (device.isConnected) {
                        StatusPill(label = "Activo", dotColor = semColors.success)
                    }
                }
                Text(
                    if (device.isPrimary) "$subtitle · Principal" else subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onAction) { Text(actionLabel) }
            if (menu != null) {
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Más opciones")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        MenuScope { menuOpen = false }.menu()
                    }
                }
            }
        }
    }
}
