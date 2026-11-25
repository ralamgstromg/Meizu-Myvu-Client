package com.myvu.client.ui.device

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.myvu.client.data.CommonDeviceActions
import com.myvu.client.data.DeviceActionItem
import com.myvu.client.data.DeviceNotificationMode
import com.myvu.client.ui.components.ChoiceRow
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.SettingsSection
import androidx.compose.foundation.layout.Box
import com.myvu.client.ui.components.ConfirmDialog

/** Marco común de las pantallas de ajustes de dispositivo: barra superior, Guardar y protección contra salir sin guardar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceSettingsScaffold(
    title: String,
    loaded: Boolean,
    dirty: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    content: @Composable () -> Unit
) {
    var askDiscard by remember { mutableStateOf(false) }
    BackHandler(enabled = dirty) { askDiscard = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { TextButton(onClick = { if (dirty) askDiscard = true else onBack() }) { Text("‹ Atrás") } },
                actions = { TextButton(onClick = onSave, enabled = loaded) { Text("Guardar") } }
            )
        }
    ) { padding ->
        if (!loaded) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                content()
            }
        }
    }

    if (askDiscard) {
        ConfirmDialog(
            title = "¿Salir sin guardar?",
            text = "Hay cambios sin guardar. Los controles de pantalla y audio de las gafas ya se aplicaron en vivo.",
            confirmLabel = "Salir",
            onConfirm = { askDiscard = false; onBack() },
            onDismiss = { askDiscard = false }
        )
    }
}

@Composable
fun DeviceHeaderSection(name: String, mac: String, battery: String) {
    SettingsSection("Dispositivo") {
        InfoRow("Nombre", name)
        InfoRow("Dirección", mac.ifBlank { "Sin vincular" })
        InfoRow("Batería", battery)
    }
}

/** Selector de acción para un gesto. Si el id guardado no está en el catálogo (p. ej. `app:paquete`) se conserva visible. */
@Composable
fun ActionChoiceRow(title: String, actionId: String, onSelected: (String) -> Unit) {
    val options = remember(actionId) {
        if (CommonDeviceActions.ALL_ACTIONS.any { it.id == actionId }) CommonDeviceActions.ALL_ACTIONS
        else CommonDeviceActions.ALL_ACTIONS + DeviceActionItem(actionId, CommonDeviceActions.getDisplayName(actionId))
    }
    val selected = options.first { it.id == actionId }
    ChoiceRow(title, options, selected, { it.displayName }, { it.description }) { onSelected(it.id) }
}

@Composable
fun NotificationModeRow(mode: DeviceNotificationMode, onSelected: (DeviceNotificationMode) -> Unit) {
    ChoiceRow("Notificaciones", DeviceNotificationMode.entries, mode, { it.displayName }, { it.description }, onSelected)
}
