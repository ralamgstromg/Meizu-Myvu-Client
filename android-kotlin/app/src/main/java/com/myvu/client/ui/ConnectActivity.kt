package com.myvu.client.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.ServiceKeepAliveHelper
import com.myvu.client.health.HealthService
import com.myvu.client.service.MirrorNotificationListener
import com.myvu.client.ui.chat.ChatActivity
import com.myvu.client.ui.panel.GlassPanelContent
import com.myvu.client.ui.panel.GlassPanelViewModel
import com.myvu.client.ui.panel.PairingOverlay
import com.myvu.client.ui.panel.PanelEvent
import com.myvu.client.ui.panel.PanelRules
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Panel de las gafas (antes una pantalla XML de ~1700 líneas). Se mantiene el nombre porque lo abren el
 * PendingIntent de la notificación del servicio y otras pantallas; la lógica está en [GlassPanelViewModel].
 */
class ConnectActivity : AppCompatActivity() {

    private val viewModel: GlassPanelViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LockScreenHelper.setupShowWhenLocked(this)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                val ctx = LocalContext.current
                val state by viewModel.state.collectAsState()
                val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    HealthService.getInstance(ctx).registerHardwareSensor()
                }

                LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.bind(); MirrorNotificationListener.requestRebindIfEnabled(ctx) }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshLocal(); HealthService.getInstance(ctx).registerHardwareSensor() }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.unbind() }
                LaunchedEffect(Unit) {
                    val missing = missingPermissions()
                    if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
                }
                LaunchedEffect(Unit) { viewModel.messages.collect { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
                LaunchedEffect(Unit) {
                    viewModel.events.collect { e ->
                        when (e) {
                            PanelEvent.OpenChat -> startActivity(Intent(ctx, ChatActivity::class.java))
                            is PanelEvent.OpenTeleprompterNote -> startActivity(
                                Intent(ctx, NoteDetailActivity::class.java)
                                    .putExtra("EXTRA_NOTE_TITLE", "Teleprompter").putExtra("EXTRA_NOTE_CONTENT", e.content)
                            )
                            PanelEvent.OpenNotificationAccess -> startActivity(MirrorNotificationListener.settingsIntent())
                            PanelEvent.RequestDozeExemption -> ServiceKeepAliveHelper.requestIgnoreBatteryOptimization(this@ConnectActivity)
                        }
                    }
                }

                Box(Modifier.fillMaxSize()) {
                    Scaffold(
                        topBar = {
                            TopAppBar(
                                title = { Text("Gafas MYVU") },
                                navigationIcon = { TextButton(onClick = { finish() }) { Text("‹ Atrás") } }
                            )
                        }
                    ) { padding ->
                        Box(Modifier.padding(padding)) {
                            GlassPanelContent(viewModel, onOpenDevices = { DeviceManagementBottomSheet.show(supportFragmentManager) })
                        }
                    }
                    if (state.pairing) {
                        PairingOverlay(
                            phase = PanelRules.phase(state.connection),
                            deviceLabel = state.glassesInfo?.lineSequence()?.firstOrNull() ?: state.mac,
                            onCancel = viewModel::cancelPairing,
                            onRetry = viewModel::connect,
                            onDone = viewModel::dismissPairing
                        )
                    }
                }
            }
        }
    }

    /** Permisos que el panel pide al abrir (los mismos de antes) para voz, avisos, contactos y salud. */
    private fun missingPermissions(): List<String> {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_SCAN) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(Manifest.permission.ACTIVITY_RECOGNITION)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.READ_CONTACTS)
            add(Manifest.permission.READ_CALENDAR)
            add(Manifest.permission.CALL_PHONE)
        }
        return wanted.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
    }
}
