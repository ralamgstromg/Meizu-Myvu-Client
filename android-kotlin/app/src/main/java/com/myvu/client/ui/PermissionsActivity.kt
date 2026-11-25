package com.myvu.client.ui

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.core.ServiceKeepAliveHelper
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.MirrorNotificationListener
import com.myvu.client.ui.permissions.PermissionAction
import com.myvu.client.ui.permissions.PermissionCatalog
import com.myvu.client.ui.permissions.PermissionCheck
import com.myvu.client.ui.permissions.PermissionItem
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Centro de permisos: qué permisos puede usar el agente, para qué sirven, si están concedidos y cómo concederlos.
 * Nada es obligatorio de entrada; cada función pide lo que necesita y se degrada si falta.
 */
class PermissionsActivity : AppCompatActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SHOWN, true).apply()
        setContent {
            MyvuTheme {
                val ctx = LocalContext.current
                // Sube al volver de una pantalla de ajustes: es lo que refresca los permisos especiales.
                var refresh by remember { mutableIntStateOf(0) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
                val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
                val items = remember { PermissionCatalog.items() }

                Scaffold(
                    topBar = { TopAppBar(title = { Text("Permisos") }, navigationIcon = { TextButton(onClick = { finish() }) { Text("‹ Atrás") } }) }
                ) { padding ->
                    LazyColumn(
                        Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            Text(
                                "Concede solo lo que vayas a usar. Cada función te pedirá su permiso cuando la necesites.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                        items(items, key = { it.title }) { item ->
                            // `refresh` fuerza releer el estado cada vez que cambia.
                            val granted = refresh >= 0 && isGranted(ctx, item)
                            PermissionCard(item, granted) {
                                when (val a = item.action) {
                                    is PermissionAction.Runtime -> runtimeLauncher.launch(a.permissions.toTypedArray())
                                    is PermissionAction.SettingsScreen -> openSettings(a)
                                    PermissionAction.BatteryExemption -> ServiceKeepAliveHelper.requestIgnoreBatteryOptimization(this@PermissionsActivity)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun openSettings(a: PermissionAction.SettingsScreen) {
        val intent = Intent(a.action)
        if (a.withPackage) intent.data = Uri.parse("package:$packageName")
        runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun isGranted(ctx: Context, item: PermissionItem): Boolean = when (item.check) {
        PermissionCheck.RUNTIME -> item.runtimePermissions.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
        PermissionCheck.NOTIFICATION_LISTENER -> MirrorNotificationListener.isEnabled(ctx)
        PermissionCheck.ACCESSIBILITY -> AutoSendAccessibilityService.isAccessibilityServiceEnabled(ctx)
        PermissionCheck.EXACT_ALARMS -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
        PermissionCheck.BATTERY -> ServiceKeepAliveHelper.isBatteryOptimizationIgnored(ctx)
    }

    companion object {
        private const val PREFS = "permissions_center"
        private const val KEY_SHOWN = "shown_once"

        /** True la primera vez, cuando aún falta un permiso esencial. */
        fun shouldShowOnFirstLaunch(context: Context): Boolean {
            if (context.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_SHOWN, false)) return false
            return PermissionCatalog.essentialRuntime().any {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun PermissionCard(item: PermissionItem, granted: Boolean, onGrant: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (granted) "✅" else "⚪")
                Text(item.title + if (item.essential) " · esencial" else "", style = MaterialTheme.typography.titleSmall)
            }
            Text(item.purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!granted) Button(onClick = onGrant) { Text("Conceder") }
        }
    }
}
