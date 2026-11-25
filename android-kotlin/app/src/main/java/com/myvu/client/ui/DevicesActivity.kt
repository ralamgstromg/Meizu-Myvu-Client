package com.myvu.client.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Modifier
import com.myvu.client.ui.devices.DevicesContent
import com.myvu.client.ui.devices.DevicesViewModel
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Una pantalla para cualquier dispositivo Bluetooth: emparejados (conectar, configurar, olvidar) y cercanos (emparejar).
 * La lógica está en [DevicesViewModel]; la lista se comparte con [DeviceManagementBottomSheet].
 */
class DevicesActivity : AppCompatActivity() {

    private val viewModel: DevicesViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Dispositivos") },
                            navigationIcon = { TextButton(onClick = { finish() }) { Text("‹ Atrás") } }
                        )
                    }
                ) { padding -> DevicesContent(viewModel, modifier = Modifier.padding(padding)) }
            }
        }
    }

    companion object {
        fun start(context: Context) {
            context.startActivity(Intent(context, DevicesActivity::class.java))
        }
    }
}
