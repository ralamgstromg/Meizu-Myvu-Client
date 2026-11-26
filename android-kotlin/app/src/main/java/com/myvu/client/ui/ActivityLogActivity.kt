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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.myvu.client.R
import com.myvu.client.app.CrashReporter
import com.myvu.client.core.DeviceSource
import com.myvu.client.core.LogBus
import com.myvu.client.core.LogEntry
import com.myvu.client.ui.components.ActionBanner
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.components.MyvuSearchField
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.SeverityBadge
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.log.ActivityLogViewModel
import com.myvu.client.ui.log.LogExport
import com.myvu.client.ui.log.LogLevelFilter
import com.myvu.client.ui.log.LogSourceFilter
import com.myvu.client.ui.theme.MyvuTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de actividad Pro: filtros independientes por fuente y severidad, estado en vivo/pausado,
 * inspección rápida de crashes persistidos, copia de trazas y exportación para soporte.
 */
class ActivityLogActivity : AppCompatActivity() {

    private val viewModel: ActivityLogViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyvuTheme {
                val s by viewModel.state.collectAsState()
                var askClear by remember { mutableStateOf(false) }
                var showCrashDialog by remember { mutableStateOf(false) }
                val listState = rememberLazyListState()
                val visible = s.visible
                val semColors = MyvuTheme.colors

                LaunchedEffect(visible.size, s.autoScroll) {
                    if (s.autoScroll && visible.isNotEmpty()) listState.scrollToItem(visible.lastIndex)
                }

                Scaffold(
                    topBar = {
                        MyvuTopBar(
                            title = "Registro de actividad",
                            subtitle = if (visible.size == s.entries.size) "${s.entries.size} eventos" else "${visible.size} de ${s.entries.size} filtrados",
                            onBack = { finish() },
                            actions = {
                                TextButton(onClick = { copyAll(visible.ifEmpty { s.entries }) }) { Text("Copiar") }
                                IconButton(onClick = { share(visible.ifEmpty { s.entries }) }) {
                                    Icon(Icons.Filled.Share, contentDescription = "Compartir registro")
                                }
                                IconButton(onClick = { askClear = true }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Limpiar registro")
                                }
                            }
                        )
                    }
                ) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                        // Estado en vivo + toggle captura
                        Card(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                StatusPill(
                                    label = if (s.loggingEnabled) "En vivo" else "Pausado",
                                    dotColor = if (s.loggingEnabled) semColors.success else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    if (s.loggingEnabled) "Capturando eventos" else "Captura pausada",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(checked = s.loggingEnabled, onCheckedChange = viewModel::setLogging)
                            }
                        }

                        if (s.crashCount > 0) {
                            ActionBanner(
                                title = "Reportes de fallo (${s.crashCount})",
                                body = "Último: ${s.latestCrashName}",
                                actionLabel = "Ver traza",
                                onAction = { showCrashDialog = true },
                                secondaryLabel = "Copiar",
                                onSecondary = { copyText("Crash MYVU", s.latestCrashText, "Traza de crash copiada") },
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }

                        // Filtros por Severidad
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LogLevelFilter.entries.forEach { lvl ->
                                val count = s.levelCounts[lvl] ?: 0
                                FilterChip(
                                    selected = s.filter.levelFilter == lvl,
                                    onClick = { viewModel.setLevelFilter(lvl) },
                                    label = { Text("${lvl.label} ($count)") }
                                )
                            }
                        }

                        // Filtros por Fuente
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LogSourceFilter.entries.forEach { src ->
                                val count = s.sourceCounts[src] ?: 0
                                FilterChip(
                                    selected = s.filter.sourceFilter == src,
                                    onClick = { viewModel.setSourceFilter(src) },
                                    label = { Text("${src.label} ($count)") }
                                )
                            }
                        }

                        MyvuSearchField(
                            value = s.filter.query,
                            onValueChange = viewModel::setQuery,
                            placeholder = "Buscar mensaje, etiqueta o dispositivo",
                            modifier = Modifier.padding(vertical = 8.dp)
                        )

                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                            Text("Seguir último evento", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            if (s.filter.isActive) {
                                TextButton(onClick = viewModel::resetFilters) { Text("Limpiar filtros") }
                            }
                            Switch(checked = s.autoScroll, onCheckedChange = viewModel::setAutoScroll)
                        }

                        if (visible.isEmpty()) {
                            EmptyStateCard(
                                title = if (!s.loggingEnabled) "Registro pausado" else "Sin eventos que mostrar",
                                subtitle = when {
                                    !s.loggingEnabled -> "Activa la captura en vivo para registrar eventos de BLE, gafas e IA."
                                    s.filter.isActive -> "Ningún evento coincide con el filtro o la búsqueda actual."
                                    else -> "Los eventos de la app y los dispositivos aparecerán aquí."
                                },
                                iconRes = R.drawable.ic_uptime,
                                actionLabel = if (s.filter.isActive) "Quitar filtros" else null,
                                onAction = if (s.filter.isActive) viewModel::resetFilters else null,
                                modifier = Modifier.padding(top = 16.dp)
                            )
                        } else {
                            LogList(
                                entries = visible,
                                state = listState,
                                onCopyEntry = { copy(it) },
                                onCopyStack = { entry ->
                                    val stack = entry.throwable?.let { Log.getStackTraceString(it) } ?: entry.message
                                    copyText("Stacktrace MYVU", stack, "Traza copiada")
                                }
                            )
                        }
                    }
                }

                if (askClear) {
                    ConfirmDialog(
                        "Limpiar registros",
                        "¿Vaciar todos los registros de actividad guardados en memoria?",
                        "Limpiar",
                        onConfirm = {
                            viewModel.clear()
                            askClear = false
                            Toast.makeText(this, "Registros limpiados", Toast.LENGTH_SHORT).show()
                        },
                        onDismiss = { askClear = false }
                    )
                }

                if (showCrashDialog) {
                    AlertDialog(
                        onDismissRequest = { showCrashDialog = false },
                        title = { Text(s.latestCrashName.ifBlank { "Crash log" }) },
                        text = {
                            Text(
                                s.latestCrashText.ifBlank { "Sin detalles" },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                copyText("Crash MYVU", s.latestCrashText, "Traza de crash copiada")
                                showCrashDialog = false
                            }) { Text("Copiar traza") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showCrashDialog = false }) { Text("Cerrar") }
                        }
                    )
                }
            }
        }
    }

    private fun copyText(label: String, text: String, toast: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, toast, Toast.LENGTH_SHORT).show()
    }

    private fun copy(entry: LogEntry) {
        copyText("Log entry", entry.formattedLine.ifEmpty { entry.message }, "Evento copiado")
    }

    private fun copyAll(entries: List<LogEntry>) {
        if (entries.isEmpty()) {
            Toast.makeText(this, "No hay eventos para copiar", Toast.LENGTH_SHORT).show()
            return
        }
        copyText("MYVU Logs", LogExport.build(entries), "${entries.size} eventos copiados")
    }

    private fun share(entries: List<LogEntry>) {
        if (entries.isEmpty()) {
            Toast.makeText(this, "No hay eventos para compartir", Toast.LENGTH_SHORT).show()
            return
        }
        try {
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
                        // El log completo viaja solo en el adjunto: EXTRA_TEXT grande revienta el binder (~1 MB).
                        putExtra(Intent.EXTRA_TEXT, "MYVU registro de actividad (${entries.size} eventos), ver adjunto")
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
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, entries.joinToString("\n") { it.formattedLine }.takeLast(SHARE_TEXT_FALLBACK_MAX_CHARS)),
                    "Compartir texto"
                )
            )
        }
    }
}

/** Tope del texto de respaldo: bien por debajo del límite de ~1 MB de una transacción binder. */
private const val SHARE_TEXT_FALLBACK_MAX_CHARS = 100_000

private fun formatEntryTime(timestamp: Long): String {
    return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestamp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LogList(
    entries: List<LogEntry>,
    state: LazyListState,
    onCopyEntry: (LogEntry) -> Unit,
    onCopyStack: (LogEntry) -> Unit
) {
    LazyColumn(Modifier.fillMaxSize(), state = state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(entries, key = { it.id }) { e ->
            var expanded by remember { mutableStateOf(false) }
            val formattedTime = remember(e.timestamp) { formatEntryTime(e.timestamp) }

            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(onClick = { expanded = !expanded }, onLongClick = { onCopyEntry(e) })
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        SeverityBadge(level = e.level)
                        Text(sourceLabel(e), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        Text(e.tag, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Text(formattedTime, fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        e.message,
                        color = if (e.level == Log.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = if (expanded) Int.MAX_VALUE else 3
                    )
                    if (expanded) {
                        e.throwable?.let {
                            Text(
                                Log.getStackTraceString(it),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onCopyEntry(e) }) { Text("Copiar línea") }
                            if (e.throwable != null) {
                                TextButton(onClick = { onCopyStack(e) }) { Text("Copiar traza") }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sourceLabel(e: LogEntry) = when (e.source) {
    DeviceSource.GLASSES -> "Gafas"
    DeviceSource.BLUETOOTH -> e.deviceName ?: "Bluetooth"
    DeviceSource.AI -> "IA"
    DeviceSource.PHONE, DeviceSource.ALL -> "Sistema"
}
