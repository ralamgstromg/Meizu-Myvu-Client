package com.myvu.client.ui.home

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.myvu.client.ui.PermissionsActivity
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Entrada de la app: cuatro pestañas (Hoy, Biblioteca, Agente, Ajustes). El resto de pantallas
 * (chat, notas, grabaciones, dispositivos, ajustes) se abren desde ellas.
 */
class HomeActivity : AppCompatActivity() {

    private val today: TodayViewModel by viewModels()
    private val library: LibraryViewModel by viewModels()
    private val agent: AgentViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = HomeTab.fromName(intent.getStringExtra(EXTRA_TAB))
        setContent {
            MyvuTheme {
                var tab by rememberSaveable { mutableStateOf(initial) }
                Scaffold(
                    bottomBar = {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                            HomeTab.entries.forEach { t ->
                                NavigationBarItem(
                                    selected = tab == t,
                                    onClick = { tab = t },
                                    icon = {
                                        Icon(
                                            painter = painterResource(t.iconRes),
                                            contentDescription = t.label,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    },
                                    label = { Text(t.label) }
                                )
                            }
                        }
                    }
                ) { padding ->
                    Box(Modifier.padding(padding)) {
                        when (tab) {
                            HomeTab.TODAY -> TodayScreen(today, onOpenAgent = { tab = HomeTab.AGENT })
                            HomeTab.LIBRARY -> LibraryScreen(library)
                            HomeTab.AGENT -> AgentScreen(agent)
                            HomeTab.SETTINGS -> MoreScreen()
                        }
                    }
                }
            }
        }
        if (savedInstanceState == null && PermissionsActivity.shouldShowOnFirstLaunch(this)) {
            startActivity(Intent(this, PermissionsActivity::class.java))
        }
    }

    companion object {
        /** Nombre de una [HomeTab] (p. ej. "AGENT"). */
        const val EXTRA_TAB = "EXTRA_TAB"
    }
}
