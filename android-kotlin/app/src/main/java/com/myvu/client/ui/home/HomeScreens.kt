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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import com.myvu.client.ui.components.ConfirmDialog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

private fun Context.open(cls: Class<*>, extras: Intent.() -> Unit = {}) = startActivity(Intent(this, cls).apply(extras))

// ------------------------------------------------------------------ Hoy

@Composable
fun TodayScreen(vm: TodayViewModel, onOpenAgent: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    var ask by remember { mutableStateOf("") }
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    val date = remember { SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "CO")).format(Date()).replaceFirstChar { it.uppercase() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column {
            Text(HomeRules.greeting(hour), style = MaterialTheme.typography.headlineMedium)
            Text(date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Card(Modifier.fillMaxWidth().clickable { DevicesActivity.start(ctx) }, shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Text(s.device, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ask, onValueChange = { ask = it }, singleLine = true, modifier = Modifier.weight(1f),
                placeholder = { Text("Pregúntale algo al agente") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    val q = ask.trim()
                    if (q.isNotEmpty()) { ask = ""; ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_INITIAL_QUERY, q) } }
                })
            )
            Button(onClick = { ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_AUTO_START_STT, true) } }) { Text("🎤") }
        }

        Card(shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tu día", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::loadBriefing) { Text("Actualizar") }
                    TextButton(onClick = vm::listen, enabled = !s.loading) { Text("Escuchar") }
                }
                if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (s.local.isNotBlank()) Text(s.local, style = MaterialTheme.typography.bodyMedium)
                if (s.external.isNotBlank()) Text(s.external, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Text("Acciones rápidas", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { ctx.open(VoiceRecorderActivity::class.java) }) { Text("🎙️ Reunión") }
            OutlinedButton(onClick = { ctx.open(NotesActivity::class.java) }) { Text("📝 Nota") }
            OutlinedButton(onClick = { ctx.open(NotesActivity::class.java) { putExtra("SHOW_REMINDERS", true) } }) { Text("⏰ Recordatorios") }
            OutlinedButton(onClick = onOpenAgent) { Text("🔁 Rutinas") }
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
        OutlinedTextField(
            value = s.query, onValueChange = vm::setQuery, singleLine = true, label = { Text("Buscar en todo") },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (label, kinds) -> FilterChip(selected = s.kinds == kinds, onClick = { vm.setKinds(kinds) }, label = { Text(label) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            OutlinedButton(onClick = { ctx.open(NotesActivity::class.java) }) { Text("📝 Nueva nota") }
            OutlinedButton(onClick = { ctx.open(VoiceRecorderActivity::class.java) }) { Text("🎙️ Grabar") }
        }
        if (s.hits.isEmpty()) {
            Text(HomeRules.emptyLibraryText(s.query), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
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
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(12.dp)) {
            Text(listOf(hit.kind.label, date).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Text(hit.title, style = MaterialTheme.typography.bodyLarge)
            if (hit.snippet.isNotBlank()) Text(hit.snippet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

private fun openHit(ctx: Context, hit: SearchIndex.Hit) {
    val id = hit.refId.toLongOrNull() ?: -1L
    when (hit.kind) {
        Kind.NOTE -> ctx.open(NoteDetailActivity::class.java) { putExtra(NoteDetailActivity.EXTRA_ITEM_TYPE, NoteDetailActivity.TYPE_NOTE); putExtra(NoteDetailActivity.EXTRA_ITEM_ID, id) }
        Kind.REMINDER -> ctx.open(NoteDetailActivity::class.java) { putExtra(NoteDetailActivity.EXTRA_ITEM_TYPE, NoteDetailActivity.TYPE_REMINDER); putExtra(NoteDetailActivity.EXTRA_ITEM_ID, id) }
        Kind.RECORDING -> ctx.open(RecordingDetailActivity::class.java) { putExtra(RecordingDetailActivity.EXTRA_RECORDING_ID, id) }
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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Agente", style = MaterialTheme.typography.headlineMedium)
        Text(
            if (s.confirmsActions) "🔒 El agente te pide confirmación antes de enviar mensajes o llamar."
            else "⚠️ El agente envía mensajes y llama sin pedir confirmación (Ajustes > Asistente de IA).",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { ctx.open(ChatActivity::class.java) }) { Text("💬 Chat") }
            OutlinedButton(onClick = { ctx.open(ChatActivity::class.java) { putExtra(ChatActivity.EXTRA_AUTO_START_STT, true) } }) { Text("🎤 Hablar") }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Rutinas", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { choosing = true }) { Text("+ Nueva") }
        }
        if (s.routines.isEmpty()) Text("Aún no tienes rutinas. Crea una para recibir tu resumen a la hora que quieras.", style = MaterialTheme.typography.bodySmall)
        s.routines.forEach { r ->
            Card(Modifier.fillMaxWidth().clickable { editing = r }, shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.bodyLarge)
                        Text(RoutineFormat.describeSchedule(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        Text(RoutineFormat.describeContent(r), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { Toast.makeText(ctx, "Ejecutando «${r.name}»…", Toast.LENGTH_SHORT).show(); vm.runNow(r) }) { Text("▶") }
                    TextButton(onClick = { deleting = r }) { Text("🗑") }
                    Switch(checked = r.enabled, onCheckedChange = { vm.save(r.copy(enabled = it)) })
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
            if (error != null) Toast.makeText(ctx, error, Toast.LENGTH_LONG).show() else { vm.save(updated); editing = null }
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

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun RoutineEditor(routine: ScheduledRoutine, onDismiss: () -> Unit, onSave: (ScheduledRoutine) -> Unit) {
    val ctx = LocalContext.current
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
                OutlinedButton(onClick = { TimePickerDialog(ctx, { _, h, m -> hour = h; minute = m }, hour, minute, false).show() }) { Text("Hora: %d:%02d".format(hour, minute)) }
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
