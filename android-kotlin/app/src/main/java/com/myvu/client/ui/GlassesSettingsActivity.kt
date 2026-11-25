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
import com.myvu.client.ui.device.DeviceSettingsScaffold
import com.myvu.client.ui.device.GlassesSettingsContent
import com.myvu.client.ui.device.GlassesSettingsViewModel
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.launch

/** Ajustes de las gafas Meizu MYVU: pantalla, audio, gestos y asistente. La lógica vive en [GlassesSettingsViewModel]. */
class GlassesSettingsActivity : AppCompatActivity() {

    private val viewModel: GlassesSettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val extraMac = intent.getStringExtra(EXTRA_MAC)
        val extraName = intent.getStringExtra(EXTRA_NAME)
        setContent {
            MyvuTheme {
                val state by viewModel.state.collectAsState()
                val scope = rememberCoroutineScope()
                val context = LocalContext.current
                LaunchedEffect(Unit) { if (!viewModel.state.value.loaded) viewModel.load(extraMac, extraName) }
                LaunchedEffect(Unit) { viewModel.messages.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() } }

                DeviceSettingsScaffold(
                    title = "Gafas",
                    loaded = state.loaded,
                    dirty = state.dirty,
                    onBack = { finish() },
                    onSave = {
                        scope.launch {
                            if (viewModel.save()) {
                                Toast.makeText(context, "Ajustes guardados y aplicados", Toast.LENGTH_SHORT).show()
                                setResult(RESULT_OK)
                                finish()
                            }
                        }
                    }
                ) {
                    GlassesSettingsContent(state, viewModel, onOpenTrackpad = {
                        startActivity(Intent(this@GlassesSettingsActivity, TrackpadActivity::class.java))
                    })
                }
            }
        }
    }

    companion object {
        const val EXTRA_MAC = "DEVICE_MAC"
        const val EXTRA_NAME = "DEVICE_NAME"

        fun open(context: Context, mac: String = "", name: String = "") = start(context, mac, name)

        fun start(context: Context, mac: String? = null, name: String? = null) {
            val intent = Intent(context, GlassesSettingsActivity::class.java).apply {
                if (!mac.isNullOrEmpty()) putExtra(EXTRA_MAC, mac)
                if (!name.isNullOrEmpty()) putExtra(EXTRA_NAME, name)
            }
            context.startActivity(intent)
        }
    }
}
