package com.myvu.client.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.myvu.client.ui.notifapps.NotificationAppsViewModel
import com.myvu.client.ui.theme.MyvuTheme

/** Elegir qué apps reflejan sus notificaciones en las gafas. Cada cambio se guarda al momento. */
class NotificationAppsActivity : AppCompatActivity() {

    private val viewModel: NotificationAppsViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                val s by viewModel.state.collectAsState()
                Scaffold(
                    topBar = { TopAppBar(title = { Text("Apps que avisan") }, navigationIcon = { TextButton(onClick = { finish() }) { Text("‹ Atrás") } }) }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                        Text(s.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                        OutlinedTextField(
                            value = s.query, onValueChange = viewModel::setQuery, singleLine = true,
                            label = { Text("Buscar app") }, modifier = Modifier.fillMaxWidth()
                        )
                        if (s.loading) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        } else {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(s.visible, key = { it.pkg }) { row ->
                                    val on = row.pkg in s.allowed
                                    Row(
                                        Modifier.fillMaxWidth().clickable(role = Role.Switch) { viewModel.toggle(row.pkg) }.padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        row.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(40.dp)) }
                                            ?: Box(Modifier.size(40.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(row.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                                            Text(row.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                        }
                                        Switch(checked = on, onCheckedChange = null)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
