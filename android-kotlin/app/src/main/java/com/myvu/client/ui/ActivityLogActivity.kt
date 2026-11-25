package com.myvu.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.myvu.client.app.CrashReporter
import com.myvu.client.core.DeviceSource
import com.myvu.client.core.LogBus
import com.myvu.client.core.LogEntry
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.log.ActivityLogViewModel
import com.myvu.client.ui.log.LogExport
import com.myvu.client.ui.log.LogPreset
import com.myvu.client.ui.theme.MyvuTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro de actividad unificado: filtros, búsqueda, exportación para soporte y limpieza. */
class ActivityLogActivity : AppCompatActivity() {

    private val viewModel: ActivityLogViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                val s by viewModel.state.collectAsState()
                var askClear by remember { mutableStateOf(false) }
                val listState = rememberLazyListState()
                val visible = s.visible

                LaunchedEffect(visible.size, s.autoScroll) {
                    if (s.autoScroll && visible.isNotEmpty()) listState.scrollToItem(visible.lastIndex)
                }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("Registro de actividad") },
                            navigationIcon = { TextButton(onClick = { finish() }) { Text("‹ Atrás") } },
                            actions = {
                                TextButton(onClick = { share(visible.ifEmpty { s.entries }) }) { Text("Compartir") }
                                TextButton(onClick = { askClear = true }) { Text("Limpiar") }
                            }
                        )
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (s.loggingEnabled) "Captura activa de todos los dispositivos" else "Registro pausado: no se capturan eventos",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    if (visible.size == s.entries.size) "${s.entries.size} eventos" else "Mostrando ${visible.size} de ${s.entries.size}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = s.loggingEnabled, onCheckedChange = viewModel::setLogging)
                        }

                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LogPreset.entries.forEach { p ->
                                FilterChip(
                                    selected = s.filter.preset == p, onClick = { viewModel.setPreset(p) },
                                    label = { Text("${p.label} ${s.counts[p] ?: 0}") }
                                )
                            }
                        }
                        OutlinedTextField(
                            value = s.filter.query, onValueChange = viewModel::setQuery, singleLine = true,
                            label = { Text("Buscar en mensaje, etiqueta o dispositivo") },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Seguir el último evento", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Switch(checked = s.autoScroll, onCheckedChange = viewModel::setAutoScroll)
                        }

                        if (visible.isEmpty()) {
                            EmptyState(
                                when {
                                    !s.loggingEnabled -> "Registro pausado. Actívalo para ver eventos en vivo."
                                    s.filter.isActive -> "Ningún evento coincide con el filtro o la búsqueda."
                                    else -> "Los eventos de la app y los dispositivos aparecerán aquí."
                                }
                            )
                        } else {
                            LogList(visible, listState) { copy(it) }
                        }
                    }
                }

                if (askClear) {
                    ConfirmDialog("Limpiar registros", "¿Vaciar todos los registros de actividad guardados en memoria?", "Limpiar",
                        onConfirm = { viewModel.clear(); askClear = false; Toast.makeText(this, "Registros limpiados", Toast.LENGTH_SHORT).show() },
                        onDismiss = { askClear = false })
                }
            }
        }
    }

    private fun copy(entry: LogEntry) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Log entry", entry.formattedLine.ifEmpty { entry.message }))
        Toast.makeText(this, "Evento copiado", Toast.LENGTH_SHORT).show()
    }

    private fun share(entries: List<LogEntry>) {
        if (entries.isEmpty()) { Toast.makeText(this, "No hay eventos para compartir", Toast.LENGTH_SHORT).show(); return }
        try {
            // Los crash reports sobreviven a reinicios: se incluyen los más recientes (con tope) para soporte.
            var budget = 200 * 1024
            val crashSections = buildList {
                for (f in CrashReporter.logFiles(this@ActivityLogActivity)) {
                    if (budget <= 0) break
                    val text = f.readText().takeLast(budget)
                    add(f.name to text)
                    budget -= text.length
                }
            }
            val text = LogExport.build(entries, crashSections = crashSections)
            val file = File(cacheDir, "myvu_activity_log.txt").also { it.writeText(text) }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "MYVU registro de actividad (${entries.size} eventos)")
                        putExtra(Intent.EXTRA_TEXT, text)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Compartir registro"
                )
            )
        } catch (e: Exception) {
            LogBus.error("Error al compartir el registro de actividad", e)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, entries.joinToString("\n") { it.formattedLine }),
                    "Compartir texto"
                )
            )
        }
    }
}

@Composable
private fun EmptyState(text: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val TIME = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LogList(entries: List<LogEntry>, state: LazyListState, onCopy: (LogEntry) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(entries, key = { it.id }) { e ->
            var expanded by remember { mutableStateOf(false) }
            val tint = when (e.level) {
                Log.ERROR -> Color(0xFFFF3B30)
                Log.WARN -> Color(0xFFFF9500)
                else -> MaterialTheme.colorScheme.onSurface
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { expanded = !expanded }, onLongClick = { onCopy(e) })
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(TIME.format(Date(e.timestamp)), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(sourceLabel(e), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        Text(levelLabel(e.level), fontSize = 11.sp, color = tint)
                    }
                    Text(e.message, color = tint, style = MaterialTheme.typography.bodySmall, maxLines = if (expanded) Int.MAX_VALUE else 3)
                    if (expanded && e.throwable != null) {
                        Text(Log.getStackTraceString(e.throwable), fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun levelLabel(level: Int) = when (level) { Log.ERROR -> "ERROR"; Log.WARN -> "AVISO"; Log.DEBUG -> "DEBUG"; else -> "INFO" }

private fun sourceLabel(e: LogEntry) = when (e.source) {
    DeviceSource.GLASSES -> "Gafas"
    DeviceSource.BLUETOOTH -> e.deviceName ?: "Bluetooth"
    DeviceSource.AI -> "IA"
    DeviceSource.PHONE, DeviceSource.ALL -> "Sistema"
}
