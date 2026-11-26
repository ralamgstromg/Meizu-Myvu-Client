package com.myvu.client.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.ui.device.DeviceSettingsScaffold
import com.myvu.client.ui.device.HeadphoneSettingsContent
import com.myvu.client.ui.device.HeadphoneSettingsViewModel
import com.myvu.client.ui.theme.MyvuTheme
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Ajustes de audífonos y dispositivos Bluetooth: toques, voz y notificaciones. La lógica vive en [HeadphoneSettingsViewModel]. */
class HeadphoneSettingsActivity : AppCompatActivity() {

    private val viewModel: HeadphoneSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        TextToSpeechHelper.init(this)
        val extraMac = intent.getStringExtra(EXTRA_MAC)
        setContent {
            MyvuTheme {
                val state by viewModel.state.collectAsState()
                val scope = rememberCoroutineScope()
                val context = LocalContext.current
                LaunchedEffect(Unit) { if (!viewModel.state.value.loaded) viewModel.load(extraMac) }
                LaunchedEffect(Unit) { viewModel.messages.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() } }

                DeviceSettingsScaffold(
                    title = state.name.ifBlank { "Dispositivo BT" },
                    loaded = state.loaded,
                    dirty = state.dirty,
                    onBack = { finish() },
                    onSave = {
                        scope.launch {
                            if (viewModel.save()) {
                                Toast.makeText(context, "Ajustes del dispositivo guardados", Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        }
                    }
                ) { HeadphoneSettingsContent(state, viewModel) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        BluetoothDeviceManager.getInstance(this).refreshAllDeviceBatteries()
        lifecycleScope.launch { viewModel.refreshBattery() }
    }

    companion object {
        const val EXTRA_MAC = "extra_mac"

        fun start(context: Context, mac: String? = null) {
            val intent = Intent(context, HeadphoneSettingsActivity::class.java).apply {
                if (!mac.isNullOrEmpty()) putExtra(EXTRA_MAC, mac)
            }
            context.startActivity(intent)
        }
    }
}
