package com.myvu.client.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.NavRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.home.HomeActivity
import com.myvu.client.ui.settings.AppearancePage
import com.myvu.client.ui.settings.AssistantPage
import com.myvu.client.ui.settings.BackupPage
import com.myvu.client.ui.settings.BackupViewModel
import com.myvu.client.ui.settings.NotificationsPage
import com.myvu.client.ui.settings.ProfileViewModel
import com.myvu.client.ui.settings.ServicesPage
import com.myvu.client.ui.settings.SettingsRoute
import com.myvu.client.ui.settings.VoicePage
import com.myvu.client.ui.theme.MyvuTheme

/**
 * Ajustes: menú con seis subpantallas (voz, servicios, notificaciones, asistente, respaldo, apariencia).
 * Atrás desde una subpantalla vuelve al menú; si es raíz de tarea vuelve a [HomeActivity].
 */
class SettingsActivity : AppCompatActivity() {

    private val backupViewModel: BackupViewModel by viewModels()
    private val profileViewModel: ProfileViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LockScreenHelper.setupShowWhenLocked(this)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                var route by rememberSaveable { mutableStateOf<SettingsRoute?>(null) }
                BackHandler(enabled = route != null) { route = null }
                val open: (Class<*>) -> Unit = { startActivity(Intent(this, it)) }

                Scaffold(
                    topBar = {
                        MyvuTopBar(
                            title = route?.title ?: "Ajustes",
                            subtitle = route?.summary,
                            onBack = { if (route != null) route = null else leave() }
                        )
                    }
                ) { padding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        when (route) {
                            null -> SettingsSection("Ajustes") {
                                SettingsRoute.entries.forEachIndexed { i, r ->
                                    if (i > 0) RowDivider()
                                    NavRow(r.title, r.summary) { route = r }
                                }
                            }
                            SettingsRoute.VOICE -> VoicePage()
                            SettingsRoute.SERVICES -> ServicesPage(open)
                            SettingsRoute.NOTIFICATIONS -> NotificationsPage(open)
                            SettingsRoute.ASSISTANT -> AssistantPage(profileViewModel, open)
                            SettingsRoute.BACKUP -> BackupPage(backupViewModel, onRestart = ::restartApp)
                            SettingsRoute.APPEARANCE -> AppearancePage(open)
                        }
                    }
                }
            }
        }
    }

    private fun leave() {
        if (isTaskRoot) {
            startActivity(
                Intent(this, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        finish()
    }

    private fun restartApp() {
        packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            ?.let { startActivity(it) }
        finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}
