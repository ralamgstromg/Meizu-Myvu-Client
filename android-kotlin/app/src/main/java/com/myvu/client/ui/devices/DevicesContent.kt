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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.R
import com.myvu.client.data.BluetoothDeviceEntity
import com.myvu.client.data.BluetoothDeviceType
import com.myvu.client.ui.ConnectActivity
import com.myvu.client.ui.GlassesSettingsActivity
import com.myvu.client.ui.HeadphoneSettingsActivity
import com.myvu.client.ui.components.ConfirmDialog

/**
 * Lista de dispositivos Bluetooth (emparejados y cercanos). Una sola implementación para la pantalla completa
 * ([com.myvu.client.ui.DevicesActivity]) y el panel inferior ([com.myvu.client.ui.DeviceManagementBottomSheet]).
 */
@Composable
fun DevicesContent(vm: DevicesViewModel, onNavigate: () -> Unit = {}, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val rows by vm.rows.collectAsState()
    val status by vm.status.collectAsState()
    val scanning by vm.scanning.collectAsState()
    var confirmForget by remember { mutableStateOf<BluetoothDeviceEntity?>(null) }
    var confirmDisconnect by remember { mutableStateOf<BluetoothDeviceEntity?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refreshStatus() }
    val enableBtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refreshStatus() }

    LifecycleEventEffect(Lifecycle.Event.ON_START) { vm.refreshStatus() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.stopScanIfRunning() }
    LaunchedEffect(Unit) { vm.messages.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }

    // Resultado del emparejamiento clásico: lo notifica el sistema, no el manager.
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

    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!status.ready) {
            item(key = "status") {
                StatusBanner(status) {
                    if (status.missingPermissions.isNotEmpty()) permissionLauncher.launch(status.missingPermissions.toTypedArray())
                    else enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                }
            }
        }
        items(rows, key = { rowKey(it) }) { row ->
            when (row) {
                is DeviceRow.Header -> Text(
                    row.title.uppercase(), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, start = 4.dp)
                )
                is DeviceRow.Empty -> Text(row.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp))
                is DeviceRow.Paired -> DeviceCard(
                    device = row.device, subtitle = DeviceRules.subtitle(row.device),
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
                        MenuItem("Configurar") {
                            when (DeviceRules.configureTarget(type)) {
                                ConfigureTarget.GLASSES -> { GlassesSettingsActivity.start(ctx, d.macAddress, d.name); onNavigate() }
                                ConfigureTarget.HEADPHONES -> { HeadphoneSettingsActivity.start(ctx, d.macAddress); onNavigate() }
                                ConfigureTarget.NONE -> Toast.makeText(ctx, "Este dispositivo no tiene ajustes propios", Toast.LENGTH_SHORT).show()
                            }
                        }
                        MenuItem("Usar como principal") { vm.makePrimary(d) }
                        if (type == BluetoothDeviceType.SMART_GLASSES) MenuItem("Panel de gafas") { open(Intent(ctx, ConnectActivity::class.java)) }
                        MenuItem("Olvidar") { confirmForget = d }
                    }
                )
                is DeviceRow.Nearby -> DeviceCard(
                    device = row.device, subtitle = "Toca para emparejar", actionLabel = "Emparejar",
                    onAction = { vm.pair(row.device) }, menu = null
                )
            }
        }
        item(key = "actions") {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::toggleScan, enabled = status.ready, modifier = Modifier.fillMaxWidth()) {
                    Text(if (scanning) "Detener búsqueda" else "Buscar dispositivos")
                }
                OutlinedButton(onClick = { vm.disconnectAll(); onNavigate() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Desconectar todo")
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

private fun rowKey(row: DeviceRow): String = when (row) {
    is DeviceRow.Header -> "h:${row.title}"
    is DeviceRow.Empty -> "e:${row.text}"
    is DeviceRow.Paired -> "p:${row.device.macAddress}"
    is DeviceRow.Nearby -> "n:${row.device.macAddress}"
}

@Composable
private fun StatusBanner(status: BluetoothStatus, onFix: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(14.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (status.missingPermissions.isNotEmpty()) "Faltan permisos de Bluetooth para buscar y conectar dispositivos." else "Bluetooth está apagado.",
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Button(onClick = onFix) { Text(if (status.missingPermissions.isNotEmpty()) "Conceder permisos" else "Encender Bluetooth") }
        }
    }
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
    Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onAction).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(32.dp))
            Column(Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (device.isPrimary) "$subtitle · Principal" else subtitle,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onAction) { Text(actionLabel) }
            if (menu != null) {
                androidx.compose.foundation.layout.Box {
                    TextButton(onClick = { menuOpen = true }) { Text("⋯") }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        MenuScope { menuOpen = false }.menu()
                    }
                }
            }
        }
    }
}
