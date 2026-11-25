package com.myvu.client.ui.home

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import com.myvu.client.ui.ActivityLogActivity
import com.myvu.client.ui.AiSettingsActivity
import com.myvu.client.ui.DevicesActivity
import com.myvu.client.ui.GlassesSettingsActivity
import com.myvu.client.ui.HeadphoneSettingsActivity
import com.myvu.client.ui.NotificationAppsActivity
import com.myvu.client.ui.PermissionsActivity
import com.myvu.client.ui.SettingsActivity
import com.myvu.client.ui.components.NavRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.theme.MyvuTheme

/** "Ajustes": cuatro grupos (dispositivos, asistente, notificaciones, sistema) en vez de una lista plana. */
class MoreFragment : Fragment() {

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { MyvuTheme { MoreScreen() } }
        }
}

@Composable
private fun MoreScreen() {
    val ctx = LocalContext.current
    fun open(target: Class<*>) = ctx.startActivity(Intent(ctx, target))

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        SettingsSection("Dispositivos") {
            NavRow("Mis dispositivos", "Conectar, emparejar y ver batería") { open(DevicesActivity::class.java) }
            RowDivider()
            NavRow("Gafas", "Pantalla, gestos y respuestas") { open(GlassesSettingsActivity::class.java) }
            RowDivider()
            NavRow("Audífonos", "Toques y lectura de notificaciones") { open(HeadphoneSettingsActivity::class.java) }
        }
        SettingsSection("Asistente") {
            NavRow("Asistente de IA", "Servicio, personalidad y acciones automáticas") { open(AiSettingsActivity::class.java) }
            RowDivider()
            NavRow("Voz, clima, respaldo y perfil") { open(SettingsActivity::class.java) }
        }
        SettingsSection("Notificaciones") {
            NavRow("Apps que avisan a las gafas") { open(NotificationAppsActivity::class.java) }
        }
        SettingsSection("Sistema") {
            NavRow("Permisos") { open(PermissionsActivity::class.java) }
            RowDivider()
            NavRow("Registro de actividad", "Para diagnosticar problemas") { open(ActivityLogActivity::class.java) }
        }
    }
}
