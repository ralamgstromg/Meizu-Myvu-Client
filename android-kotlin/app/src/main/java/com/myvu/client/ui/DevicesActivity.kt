package com.myvu.client.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.devices.DevicesContent
import com.myvu.client.ui.devices.DevicesViewModel
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Gestión unificada de dispositivos Bluetooth: emparejados (conectar, configurar, olvidar) y cercanos (emparejar).
 */
class DevicesActivity : AppCompatActivity() {

    private val viewModel: DevicesViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                Scaffold(
                    topBar = {
                        MyvuTopBar(
                            title = "Dispositivos",
                            subtitle = "Gafas MYVU, audífonos y accesorios",
                            onBack = { finish() }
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
