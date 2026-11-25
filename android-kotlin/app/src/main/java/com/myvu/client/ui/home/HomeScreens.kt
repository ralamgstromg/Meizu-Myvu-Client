package com.myvu.client.ui.home

import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.myvu.client.R
import com.myvu.client.core.Prefs
import com.myvu.client.routines.RoutineAction
import com.myvu.client.routines.RoutineChannel
import com.myvu.client.routines.RoutineFormat
import com.myvu.client.routines.ScheduledRoutine
import com.myvu.client.search.SearchIndex
import com.myvu.client.search.SearchIndex.Kind
import com.myvu.client.ui.DevicesActivity
import com.myvu.client.ui.NoteDetailActivity
import com.myvu.client.ui.NotesActivity
import com.myvu.client.ui.RecordingDetailActivity
import com.myvu.client.ui.VoiceRecorderActivity
import com.myvu.client.ui.chat.ChatActivity
import com.myvu.client.ui.components.ActionBanner
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.components.MyvuSearchField
import com.myvu.client.ui.components.QuickActionButton
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.UUID

private fun Context.open(cls: Class<*>, extras: Intent.() -> Unit = {}) =
    startActivity(Intent(this, cls).apply(extras))

// ------------------------------------------------------------------ Hoy

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TodayScreen(vm: TodayViewModel, onOpenAgent: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    var ask by remember { mutableStateOf("") }
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val locale = remember { Prefs.userLocale(ctx) }
    val date = remember(locale) {
        SimpleDateFormat("EEEE d 'de' MMMM", locale).format(Date()).replaceFirstChar { it.uppercase(locale) }
    }
    val semColors = MyvuTheme.colors

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        vm.refreshConnectionState()
        vm.refreshProactiveContext()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(HomeRules.greeting(hour), style = MaterialTheme.typography.headlineMedium)
                Text(date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusPill(
                label = if (s.deviceConnected) "Conectado" else "Sin gafas",
                dotColor = if (s.deviceConnected) semColors.success else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Tarjeta Hero de dispositivo
        Card(
            Modifier.fillMaxWidth().clickable { DevicesActivity.start(ctx) },
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_glasses),
                    contentDescription = null,
                    tint = if (s.deviceConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp)
                )
                Column(Modifier.weight(1f)) {
                    Text(s.device, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        if (s.deviceConnected) "Toca para gestionar dispositivos o panel HUD" else "Toca para conectar tus gafas o audífonos",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                s.glassesBattery?.let { bat ->
                    StatusPill(
                        label = "$bat%",
                        dotColor = if (bat <= 15) MaterialTheme.colorScheme.error else semColors.success
                    )
                }
            }
        }

        s.lastError?.let { err ->
            ActionBanner(
                title = "Problema de conexión",
                body = err.userMessage,
                actionLabel = "Reintentar",
                onAction = vm::retryConnection
            )
        }

        // Tarjeta proactiva inteligente (reunión próxima, recordatorios vencidos o resumen de pendientes)
        ProactiveInsightBanner(s, ctx)

        // Entrada rápida hacia el agente IA (texto o voz)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ask,
                onValueChange = { ask = it },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
                placeholder = { Text("Pregúntale algo al agente...") },
                trailingIcon = {
                    if (ask.isNotBlank()) {
                        IconButton(onClick = {
                            val q = ask.trim()
                            ask = ""
                            ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_INITIAL_QUERY, q) }
                        }) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    val q = ask.trim()
                    if (q.isNotEmpty()) {
                        ask = ""
                        ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_INITIAL_QUERY, q) }
                    }
                })
            )
            FilledIconButton(
                onClick = { ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_AUTO_START_STT, true) } },
                modifier = Modifier.size(52.dp)
            ) {
                Icon(painter = painterResource(R.drawable.ic_mic), contentDescription = "Hablar con el agente")
            }
        }

        // Resumen del día
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tu día", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = vm::loadBriefing) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Actualizar")
                    }
                    TextButton(onClick = vm::listen, enabled = !s.loading) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(" Escuchar")
                    }
                }
                if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (s.local.isNotBlank()) Text(s.local, style = MaterialTheme.typography.bodyMedium)
                if (s.external.isNotBlank()) {
                    Text(s.external, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Text("Acciones rápidas", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickActionButton("Reunión", R.drawable.ic_mic, onClick = { ctx.open(VoiceRecorderActivity::class.java) })
            QuickActionButton("Nota", R.drawable.ic_note, onClick = { ctx.open(NotesActivity::class.java) })
            QuickActionButton("Recordatorios", R.drawable.ic_add_alarm, onClick = {
                ctx.open(NotesActivity::class.java) { putExtra("SHOW_REMINDERS", true) }
            })
            QuickActionButton("Rutinas", R.drawable.ic_sparkle, onClick = onOpenAgent)
        }
    }
}

@Composable
private fun ProactiveInsightBanner(s: TodayUiState, ctx: Context) {
    val meeting = s.nextMeetingTitle
    val meetingMins = s.nextMeetingInMin
    val semColors = MyvuTheme.colors

    when {
        meeting != null && meetingMins != null && meetingMins in 0..90 -> {
            ActionBanner(
                title = "Próxima reunión en $meetingMins min",
                body = meeting,
                containerColor = semColors.infoContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                actionLabel = "Preparar con IA",
                onAction = {
                    ctx.open(ChatActivity::class.java) {
                        putExtra(ChatActivity.EXTRA_INITIAL_QUERY, "Ayúdame a preparar puntos clave para mi reunión: $meeting")
                    }
                },
                secondaryLabel = "Grabar",
                onSecondary = { ctx.open(VoiceRecorderActivity::class.java) }
            )
        }
        s.overdueRemindersCount > 0 -> {
            val count = s.overdueRemindersCount
            ActionBanner(
                title = if (count == 1) "1 recordatorio vencido" else "$count recordatorios vencidos",
                body = "Revisa o reprograma tus recordatorios pendientes.",
                containerColor = semColors.warningContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                actionLabel = "Ver recordatorios",
                onAction = { ctx.open(NotesActivity::class.java) { putExtra("SHOW_REMINDERS", true) } }
            )
        }
        !s.nextReminderTitle.isNullOrBlank() && s.nextReminderInMin != null -> {
            ActionBanner(
                title = "Siguiente recordatorio",
                body = "${s.nextReminderTitle} · en ${s.nextReminderInMin} min",
                containerColor = semColors.successContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                actionLabel = "Abrir",
                onAction = { ctx.open(NotesActivity::class.java) { putExtra("SHOW_REMINDERS", true) } }
            )
        }
        s.pendingTasksCount > 0 -> {
            ActionBanner(
                title = "Tareas pendientes",
                body = "Tienes ${s.pendingTasksCount} tarea(s) abierta(s) en tu lista.",
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                actionLabel = "Organizar con IA",
                onAction = {
                    ctx.open(ChatActivity::class.java) {
                        putExtra(ChatActivity.EXTRA_INITIAL_QUERY, "Revisa mis tareas y ayúdame a priorizar mi día")
                    }
                }
            )
        }
    }
}

// ------------------------------------------------------------------ Biblioteca

@Composable
fun LibraryScreen(vm: LibraryViewModel) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    val filters = remember { HomeRules.libraryFilters() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MyvuSearchField(
            value = s.query,
            onValueChange = vm::setQuery,
            placeholder = "Buscar en notas, grabaciones, chat y tareas",
            modifier = Modifier.padding(top = 10.dp)
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            filters.forEach { (label, kinds) ->
                FilterChip(
                    selected = s.kinds == kinds,
                    onClick = { vm.setKinds(kinds) },
                    label = { Text(label) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            QuickActionButton("Nueva nota", R.drawable.ic_note, onClick = { ctx.open(NotesActivity::class.java) }, modifier = Modifier.weight(1f))
            QuickActionButton("Grabar audio", R.drawable.ic_mic, onClick = { ctx.open(VoiceRecorderActivity::class.java) }, modifier = Modifier.weight(1f))
        }
        if (s.hits.isEmpty()) {
            EmptyStateCard(
                title = if (s.query.isBlank()) "Tu biblioteca está vacía" else "Sin resultados",
                subtitle = HomeRules.emptyLibraryText(s.query),
                iconRes = R.drawable.ic_note,
                actionLabel = if (s.query.isBlank()) "Crear primera nota" else "Limpiar búsqueda",
                onAction = {
                    if (s.query.isBlank()) ctx.open(NotesActivity::class.java) else vm.setQuery("")
                },
                modifier = Modifier.padding(top = 8.dp)
            )
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.hits, key = { "${it.kind}:${it.refId}" }) { hit -> HitCard(hit) { openHit(ctx, hit) } }
            }
        }
    }
}

@Composable
private fun HitCard(hit: SearchIndex.Hit, onClick: () -> Unit) {
    val date = if (hit.date > 0) DateUtils.getRelativeTimeSpanString(hit.date).toString() else ""
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOf(hit.kind.label, date).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(hit.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (hit.snippet.isNotBlank()) {
                Text(hit.snippet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
        }
    }
}

private fun openHit(ctx: Context, hit: SearchIndex.Hit) {
    val id = hit.refId.toLongOrNull() ?: -1L
    when (hit.kind) {
        Kind.NOTE -> ctx.open(NoteDetailActivity::class.java) {
            putExtra(NoteDetailActivity.EXTRA_ITEM_TYPE, NoteDetailActivity.TYPE_NOTE)
            putExtra(NoteDetailActivity.EXTRA_ITEM_ID, id)
        }
        Kind.REMINDER -> ctx.open(NoteDetailActivity::class.java) {
            putExtra(NoteDetailActivity.EXTRA_ITEM_TYPE, NoteDetailActivity.TYPE_REMINDER)
            putExtra(NoteDetailActivity.EXTRA_ITEM_ID, id)
        }
        Kind.RECORDING -> ctx.open(RecordingDetailActivity::class.java) {
            putExtra(RecordingDetailActivity.EXTRA_RECORDING_ID, id)
        }
        Kind.TODO -> ctx.open(NotesActivity::class.java)
        Kind.CHAT -> ctx.open(ChatActivity::class.java)
    }
}

// ------------------------------------------------------------------ Agente

@Composable
fun AgentScreen(vm: AgentViewModel) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    var editing by remember { mutableStateOf<ScheduledRoutine?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ScheduledRoutine?>(null) }
    val semColors = MyvuTheme.colors

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Agente IA", style = MaterialTheme.typography.headlineMedium)

        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (s.confirmsActions) MaterialTheme.colorScheme.surface else semColors.warningContainer
            )
        ) {
            Row(
                Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (s.confirmsActions) Icons.Filled.Lock else Icons.Filled.Warning,
                    contentDescription = null,
                    tint = if (s.confirmsActions) semColors.success else semColors.warning
                )
                Text(
                    if (s.confirmsActions) "Modo seguro activo: pide confirmación antes de enviar mensajes o llamar."
                    else "Ejecución directa: envía mensajes y llama sin confirmar (Ajustes > Asistente de IA).",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { ctx.open(ChatActivity::class.java) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(painter = painterResource(R.drawable.ic_sparkle), contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Abrir Chat")
            }
            OutlinedButton(
                onClick = { ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_AUTO_START_STT, true) } },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(painter = painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Hablar")
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Text("Rutinas automáticas", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { choosing = true }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" Nueva")
            }
        }

        if (s.routines.isEmpty()) {
            EmptyStateCard(
                title = "Sin rutinas configuradas",
                subtitle = "Programa resúmenes diarios de agenda, tareas, correos y clima por voz o HUD.",
                iconRes = R.drawable.ic_sparkle,
                actionLabel = "Crear rutina",
                onAction = { choosing = true }
            )
        } else {
            s.routines.forEach { r ->
                Card(
                    Modifier.fillMaxWidth().clickable { editing = r },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(RoutineFormat.describeSchedule(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            Text(RoutineFormat.describeContent(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = {
                            Toast.makeText(ctx, "Ejecutando «${r.name}»…", Toast.LENGTH_SHORT).show()
                            vm.runNow(r)
                        }) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "Ejecutar ahora")
                        }
                        IconButton(onClick = { deleting = r }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Borrar rutina", tint = MaterialTheme.colorScheme.error)
                        }
                        Switch(checked = r.enabled, onCheckedChange = { vm.save(r.copy(enabled = it)) })
                    }
                }
            }
        }
    }

    if (choosing) TemplateDialog(
        onPick = { choosing = false; editing = it },
        onDismiss = { choosing = false }
    )
    editing?.let { r ->
        RoutineEditor(r, onDismiss = { editing = null }, onSave = { updated ->
            val error = RoutineFormat.validate(updated)
            if (error != null) Toast.makeText(ctx, error, Toast.LENGTH_LONG).show()
            else { vm.save(updated); editing = null }
        })
    }
    deleting?.let { r ->
        ConfirmDialog("Borrar rutina", "¿Borrar «${r.name}»?", "Borrar", onConfirm = { vm.delete(r); deleting = null }, onDismiss = { deleting = null })
    }
}

@Composable
private fun TemplateDialog(onPick: (ScheduledRoutine) -> Unit, onDismiss: () -> Unit) {
    val templates = remember { ScheduledRoutine.templates() }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Nueva rutina") },
        text = {
            Column {
                templates.forEach { t ->
                    TextButton(onClick = { onPick(t.copy(id = UUID.randomUUID().toString())) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${t.name} (${RoutineFormat.describeSchedule(t)})")
                    }
                }
                TextButton(onClick = {
                    onPick(ScheduledRoutine(UUID.randomUUID().toString(), "Mi rutina", 8, 0, ScheduledRoutine.WEEKDAYS, setOf(RoutineAction.AGENDA), setOf(RoutineChannel.NOTIFICATION)))
                }, modifier = Modifier.fillMaxWidth()) { Text("Rutina en blanco") }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutineEditor(routine: ScheduledRoutine, onDismiss: () -> Unit, onSave: (ScheduledRoutine) -> Unit) {
    val ctx = LocalContext.current
    val locale = remember { Prefs.userLocale(ctx) }
    var name by remember { mutableStateOf(routine.name) }
    var hour by remember { mutableStateOf(routine.hour) }
    var minute by remember { mutableStateOf(routine.minute) }
    var days by remember { mutableStateOf(routine.days) }
    var actions by remember { mutableStateOf(routine.actions) }
    var channels by remember { mutableStateOf(routine.channels) }

    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Rutina") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = { TimePickerDialog(ctx, { _, h, m -> hour = h; minute = m }, hour, minute, false).show() }) {
                    Text(String.format(locale, "Hora: %d:%02d", hour, minute))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RoutineFormat.WEEK.forEach { (day, label) ->
                        FilterChip(selected = day in days, onClick = { days = if (day in days) days - day else days + day }, label = { Text(label) })
                    }
                }
                Text("Incluir", style = MaterialTheme.typography.titleSmall)
                RoutineAction.values().forEach { a -> LabeledCheck(a.label, a in actions) { actions = if (it) actions + a else actions - a } }
                Text("Entregar por", style = MaterialTheme.typography.titleSmall)
                RoutineChannel.values().forEach { c -> LabeledCheck(c.label, c in channels) { channels = if (it) channels + c else channels - c } }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(routine.copy(name = name.trim().ifBlank { "Rutina" }, hour = hour, minute = minute, days = days, actions = actions, channels = channels.ifEmpty { setOf(RoutineChannel.NOTIFICATION) }))
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

@Composable
private fun LabeledCheck(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}
