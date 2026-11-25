package com.myvu.client.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.myvu.client.R
import com.myvu.client.ai.VoiceNoteRecorder
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.database.Note
import com.myvu.client.database.NoteRepository
import com.myvu.client.database.Reminder
import com.myvu.client.database.ReminderRepository
import com.myvu.client.reminder.ReminderScheduler
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.components.MyvuSearchField
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class NotesActivity : AppCompatActivity() {

    private lateinit var noteRepo: NoteRepository
    private lateinit var reminderRepo: ReminderRepository
    private lateinit var voiceRecorder: VoiceNoteRecorder

    private var selectedTab by mutableIntStateOf(0) // 0 = Notas, 1 = Recordatorios
    private var filterMode by mutableStateOf("ALL") // ALL, TEXT, VOICE, REMINDERS, PENDING
    private var searchQuery by mutableStateOf("")
    private var notes by mutableStateOf<List<Note>>(emptyList())
    private var reminders by mutableStateOf<List<Reminder>>(emptyList())
    private var glassesBattery by mutableStateOf<Int?>(null)

    private var editingNoteDialog by mutableStateOf<Pair<Note?, Boolean>?>(null)
    private var editingReminderDialog by mutableStateOf<Reminder?>(null)
    private var showReminderDialog by mutableStateOf(false)

    private var searchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LockScreenHelper.setupShowWhenLocked(this)

        noteRepo = NoteRepository(this)
        reminderRepo = ReminderRepository(this)
        voiceRecorder = VoiceNoteRecorder(this)

        handleIntent(intent)

        setContent {
            MyvuTheme {
                NotesScreen(
                    selectedTab = selectedTab,
                    filterMode = filterMode,
                    searchQuery = searchQuery,
                    notes = notes,
                    reminders = reminders,
                    glassesBattery = glassesBattery,
                    editingNoteDialog = editingNoteDialog,
                    showReminderDialog = showReminderDialog,
                    editingReminderDialog = editingReminderDialog,
                    onBack = { finish() },
                    onOpenDevices = { DeviceManagementBottomSheet.show(supportFragmentManager) },
                    onRefreshBattery = {
                        val conn = MyvuService.activeConnection()
                        if (conn != null && conn.state() == ConnectionState.READY) {
                            conn.queryBatteryInfo(force = true)
                            Toast.makeText(this, "Actualizando batería de gafas...", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Gafas desconectadas", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onTabSelect = { tab -> selectedTab = tab },
                    onFilterChange = { mode ->
                        filterMode = mode
                        if (mode == "REMINDERS" || mode == "PENDING") selectedTab = 1
                        else if (mode == "TEXT" || mode == "VOICE") selectedTab = 0
                        performSearch()
                    },
                    onSearchChange = { q ->
                        searchQuery = q
                        performSearch()
                    },
                    onOpenDetail = { type, id -> openNoteDetail(type, id) },
                    onPlayAudio = { path ->
                        voiceRecorder.playAudio(path) {}
                    },
                    onDeleteNote = { note ->
                        noteRepo.deleteNote(note.id)
                        performSearch()
                        Toast.makeText(this, "Nota eliminada", Toast.LENGTH_SHORT).show()
                    },
                    onDeleteReminder = { rem ->
                        ReminderScheduler.cancelReminder(this, rem.alarmRequestCode)
                        reminderRepo.deleteReminder(rem.id)
                        performSearch()
                        Toast.makeText(this, "Recordatorio eliminado", Toast.LENGTH_SHORT).show()
                    },
                    onNewTextNote = { editingNoteDialog = null to false },
                    onNewVoiceNote = { editingNoteDialog = null to true },
                    onNewReminder = { editingReminderDialog = null; showReminderDialog = true },
                    onDismissNoteDialog = { editingNoteDialog = null },
                    onSaveNote = { existing, title, body, type, audioPath, durationSec, tags ->
                        if (existing == null || existing.id == 0L) {
                            noteRepo.createNote(
                                title = title,
                                body = body,
                                type = type,
                                audioPath = audioPath,
                                durationSec = durationSec,
                                tags = tags
                            )
                        } else {
                            existing.title = title
                            existing.body = body
                            existing.type = type
                            existing.audioPath = audioPath
                            existing.durationSec = durationSec
                            existing.tags = tags
                            noteRepo.update(existing)
                        }
                        editingNoteDialog = null
                        performSearch()
                        Toast.makeText(this, "Nota guardada", Toast.LENGTH_SHORT).show()
                    },
                    onDismissReminderDialog = { showReminderDialog = false; editingReminderDialog = null },
                    onSaveReminder = { existing, title, body, triggerAt ->
                        if (existing == null || existing.id == 0L) {
                            val created = reminderRepo.createReminder(title, body, triggerAt)
                            if (created != null) {
                                ReminderScheduler.scheduleReminder(this, created.id, triggerAt, created.alarmRequestCode)
                            }
                        } else {
                            existing.title = title
                            existing.body = body
                            existing.triggerAt = triggerAt
                            reminderRepo.update(existing)
                            ReminderScheduler.scheduleReminder(this, existing.id, triggerAt, existing.alarmRequestCode)
                        }
                        showReminderDialog = false
                        editingReminderDialog = null
                        performSearch()
                        Toast.makeText(this, "Recordatorio guardado", Toast.LENGTH_SHORT).show()
                    },
                    voiceRecorder = voiceRecorder,
                    hasMicPermission = {
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    },
                    requestMicPermission = {
                        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 101)
                    },
                    pickDate = { cal, onPicked ->
                        DatePickerDialog(
                            this,
                            { _, y, m, d ->
                                cal.set(Calendar.YEAR, y)
                                cal.set(Calendar.MONTH, m)
                                cal.set(Calendar.DAY_OF_MONTH, d)
                                onPicked(cal.timeInMillis)
                            },
                            cal.get(Calendar.YEAR),
                            cal.get(Calendar.MONTH),
                            cal.get(Calendar.DAY_OF_MONTH)
                        ).show()
                    },
                    pickTime = { cal, onPicked ->
                        TimePickerDialog(
                            this,
                            { _, h, min ->
                                cal.set(Calendar.HOUR_OF_DAY, h)
                                cal.set(Calendar.MINUTE, min)
                                cal.set(Calendar.SECOND, 0)
                                onPicked(cal.timeInMillis)
                            },
                            cal.get(Calendar.HOUR_OF_DAY),
                            cal.get(Calendar.MINUTE),
                            true
                        ).show()
                    }
                )
            }
        }

        performSearch()
        updateBattery()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        performSearch()
        updateBattery()
    }

    override fun onDestroy() {
        super.onDestroy()
        voiceRecorder.shutdown()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra("SHOW_REMINDERS", false) ||
            intent.getStringExtra("EXTRA_FILTER") == "REMINDERS" ||
            intent.getStringExtra("PAGE") == "REMINDERS"
        ) {
            filterMode = "REMINDERS"
            selectedTab = 1
        }
        if (intent.getBooleanExtra("AUTO_RECORD_VOICE", false)) {
            intent.putExtra("AUTO_RECORD_VOICE", false)
            editingNoteDialog = null to true
        }
    }

    private fun performSearch() {
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            delay(200L)
            val q = searchQuery.trim()
            val mode = filterMode
            val (nList, rList) = withContext(Dispatchers.IO) {
                when (mode) {
                    "TEXT" -> noteRepo.search(q, "TEXT") to emptyList()
                    "VOICE" -> noteRepo.search(q, "VOICE") to emptyList()
                    "REMINDERS" -> emptyList<Note>() to reminderRepo.search(q, "ALL")
                    "PENDING" -> emptyList<Note>() to reminderRepo.search(q, "PENDING")
                    else -> noteRepo.search(q, "ALL") to reminderRepo.search(q, "ALL")
                }
            }
            notes = nList
            reminders = rList
        }
    }

    private fun updateBattery() {
        val conn = MyvuService.activeConnection()
        glassesBattery = if (conn != null && conn.state() == ConnectionState.READY) {
            val bat = conn.glassesInfo()?.battery ?: -1
            if (bat in 0..100) bat else { conn.queryBatteryInfo(); null }
        } else null
    }

    private fun openNoteDetail(type: String, id: Long) {
        startActivity(Intent(this, NoteDetailActivity::class.java).apply {
            putExtra(NoteDetailActivity.EXTRA_ITEM_TYPE, type)
            putExtra(NoteDetailActivity.EXTRA_ITEM_ID, id)
        })
    }
}

@Composable
private fun NotesScreen(
    selectedTab: Int,
    filterMode: String,
    searchQuery: String,
    notes: List<Note>,
    reminders: List<Reminder>,
    glassesBattery: Int?,
    editingNoteDialog: Pair<Note?, Boolean>?,
    showReminderDialog: Boolean,
    editingReminderDialog: Reminder?,
    onBack: () -> Unit,
    onOpenDevices: () -> Unit,
    onRefreshBattery: () -> Unit,
    onTabSelect: (Int) -> Unit,
    onFilterChange: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onOpenDetail: (String, Long) -> Unit,
    onPlayAudio: (String) -> Unit,
    onDeleteNote: (Note) -> Unit,
    onDeleteReminder: (Reminder) -> Unit,
    onNewTextNote: () -> Unit,
    onNewVoiceNote: () -> Unit,
    onNewReminder: () -> Unit,
    onDismissNoteDialog: () -> Unit,
    onSaveNote: (Note?, String, String, String, String?, Int, String) -> Unit,
    onDismissReminderDialog: () -> Unit,
    onSaveReminder: (Reminder?, String, String, Long) -> Unit,
    voiceRecorder: VoiceNoteRecorder,
    hasMicPermission: () -> Boolean,
    requestMicPermission: () -> Unit,
    pickDate: (Calendar, (Long) -> Unit) -> Unit,
    pickTime: (Calendar, (Long) -> Unit) -> Unit
) {
    val sem = MyvuTheme.colors
    var showCreateMenu by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            MyvuTopBar(
                title = "Notas y Recordatorios",
                subtitle = "${notes.size} notas • ${reminders.size} recordatorios",
                onBack = onBack,
                actions = {
                    glassesBattery?.let { bat ->
                        StatusPill(
                            label = "$bat%",
                            dotColor = if (bat <= 15) MaterialTheme.colorScheme.error else sem.success,
                            modifier = Modifier.clickable(onClick = onRefreshBattery).padding(end = 4.dp)
                        )
                    }
                    IconButton(onClick = onOpenDevices) {
                        Icon(painterResource(R.drawable.ic_bluetooth_device), contentDescription = "Dispositivos")
                    }
                }
            )
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End) {
                DropdownMenu(expanded = showCreateMenu, onDismissRequest = { showCreateMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Nota de texto") },
                        onClick = { showCreateMenu = false; onNewTextNote() }
                    )
                    DropdownMenuItem(
                        text = { Text("Nota de voz") },
                        onClick = { showCreateMenu = false; onNewVoiceNote() }
                    )
                    DropdownMenuItem(
                        text = { Text("Recordatorio HUD") },
                        onClick = { showCreateMenu = false; onNewReminder() }
                    )
                }
                ExtendedFloatingActionButton(
                    onClick = { showCreateMenu = true },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Nuevo") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(selected = selectedTab == 0, onClick = { onTabSelect(0) }, text = { Text("Notas (${notes.size})") })
                Tab(selected = selectedTab == 1, onClick = { onTabSelect(1) }, text = { Text("Recordatorios (${reminders.size})") })
            }

            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MyvuSearchField(
                    value = searchQuery,
                    onValueChange = onSearchChange,
                    placeholder = "Buscar por título, contenido o #tag..."
                )

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        "ALL" to "Todo",
                        "TEXT" to "Texto",
                        "VOICE" to "Voz",
                        "REMINDERS" to "Recordatorios",
                        "PENDING" to "Pendientes"
                    ).forEach { (id, label) ->
                        FilterChip(selected = filterMode == id, onClick = { onFilterChange(id) }, label = { Text(label) })
                    }
                }
            }

            if (selectedTab == 0) {
                if (notes.isEmpty()) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        EmptyStateCard(
                            title = "Sin notas aún",
                            subtitle = "Crea una nota rápida de texto o dicta una nota de voz con transcripción.",
                            iconRes = R.drawable.ic_note,
                            actionLabel = "Crear nota",
                            onAction = onNewTextNote
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(notes, key = { it.id }) { n ->
                            NoteCard(
                                note = n,
                                onOpen = { onOpenDetail(NoteDetailActivity.TYPE_NOTE, n.id) },
                                onTagClick = { tag -> onSearchChange(tag) },
                                onPlayAudio = { n.audioPath?.let(onPlayAudio) },
                                onDelete = { onDeleteNote(n) }
                            )
                        }
                    }
                }
            } else {
                if (reminders.isEmpty()) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        EmptyStateCard(
                            title = "Sin recordatorios aún",
                            subtitle = "Programa un recordatorio para recibir alerta en el teléfono y en las gafas.",
                            iconRes = R.drawable.ic_add_alarm,
                            actionLabel = "Crear recordatorio",
                            onAction = onNewReminder
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(reminders, key = { it.id }) { r ->
                            ReminderCard(
                                reminder = r,
                                onOpen = { onOpenDetail(NoteDetailActivity.TYPE_REMINDER, r.id) },
                                onDelete = { onDeleteReminder(r) }
                            )
                        }
                    }
                }
            }
        }
    }

    editingNoteDialog?.let { (existing, startInVoice) ->
        EditNoteDialog(
            existing = existing,
            startInVoiceMode = startInVoice,
            voiceRecorder = voiceRecorder,
            hasMicPermission = hasMicPermission,
            requestMicPermission = requestMicPermission,
            onDismiss = onDismissNoteDialog,
            onSave = { title, body, type, audioPath, durationSec, tags ->
                onSaveNote(existing, title, body, type, audioPath, durationSec, tags)
            },
            onDelete = { existing?.let(onDeleteNote); onDismissNoteDialog() }
        )
    }

    if (showReminderDialog) {
        EditReminderDialog(
            existing = editingReminderDialog,
            pickDate = pickDate,
            pickTime = pickTime,
            onDismiss = onDismissReminderDialog,
            onSave = { title, body, triggerAt ->
                onSaveReminder(editingReminderDialog, title, body, triggerAt)
            },
            onDelete = { editingReminderDialog?.let(onDeleteReminder); onDismissReminderDialog() }
        )
    }
}

@Composable
private fun NoteCard(
    note: Note,
    onOpen: () -> Unit,
    onTagClick: (String) -> Unit,
    onPlayAudio: () -> Unit,
    onDelete: () -> Unit
) {
    val sdf = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    label = if (note.type == "VOICE") "VOZ" else "TEXTO",
                    dotColor = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.weight(1f))
                Text(
                    sdf.format(Date(note.updatedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (note.title.isNotBlank()) {
                Text(note.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                note.body.ifBlank { "Sin contenido" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (note.tags.isNotBlank()) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    note.tags.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { raw ->
                        val tag = if (raw.startsWith("#")) raw else "#$raw"
                        FilterChip(selected = false, onClick = { onTagClick(tag) }, label = { Text(tag) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (!note.audioPath.isNullOrBlank()) {
                    IconButton(onClick = onPlayAudio) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = "Reproducir audio")
                    }
                }
                IconButton(onClick = onOpen) {
                    Icon(Icons.Filled.Edit, contentDescription = "Abrir")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun ReminderCard(
    reminder: Reminder,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val sem = MyvuTheme.colors
    val sdf = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()) }
    val isPending = reminder.state.equals("PENDING", ignoreCase = true)
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusPill(
                    label = reminder.state,
                    dotColor = if (isPending) sem.warning else sem.success
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "Programado: ${sdf.format(Date(reminder.triggerAt))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (reminder.title.isNotBlank()) {
                Text(reminder.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                reminder.body.ifBlank { "Sin detalle" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(onClick = onOpen) {
                    Icon(Icons.Filled.Edit, contentDescription = "Abrir")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun EditNoteDialog(
    existing: Note?,
    startInVoiceMode: Boolean,
    voiceRecorder: VoiceNoteRecorder,
    hasMicPermission: () -> Boolean,
    requestMicPermission: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (title: String, body: String, type: String, audioPath: String?, durationSec: Int, tags: String) -> Unit,
    onDelete: () -> Unit
) {
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var body by remember { mutableStateOf(existing?.body ?: "") }
    var tags by remember { mutableStateOf(existing?.tags ?: "") }
    var isVoice by remember { mutableStateOf(existing?.type == "VOICE" || (existing == null && startInVoiceMode)) }
    var audioPath by remember { mutableStateOf(existing?.audioPath) }
    var durationSec by remember { mutableIntStateOf(existing?.durationSec ?: 0) }
    var isRecording by remember { mutableStateOf(false) }
    var isTranscribing by remember { mutableStateOf(false) }
    var voiceStatus by remember { mutableStateOf(if (!audioPath.isNullOrBlank()) "Nota de voz grabada" else "") }

    AlertDialog(
        onDismissRequest = {
            if (voiceRecorder.isCurrentlyRecording) voiceRecorder.cancelRecording()
            voiceRecorder.stopPlayback()
            onDismiss()
        },
        title = { Text(if (existing == null || existing.id == 0L) "Nueva nota" else "Editar nota") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !isVoice, onClick = { isVoice = false }, label = { Text("Texto") })
                    FilterChip(selected = isVoice, onClick = { isVoice = true }, label = { Text("Voz") })
                }

                if (isVoice) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !isTranscribing,
                            onClick = {
                                if (!hasMicPermission()) {
                                    requestMicPermission()
                                    return@Button
                                }
                                if (isRecording) {
                                    isRecording = false
                                    isTranscribing = true
                                    voiceStatus = "Transcribiendo..."
                                    voiceRecorder.stopRecording { path, transcript ->
                                        audioPath = path
                                        durationSec = voiceRecorder.getRecordingDurationSeconds()
                                        if (transcript.isNotBlank()) {
                                            body = if (body.isBlank()) transcript else "$body\n$transcript"
                                        }
                                        isTranscribing = false
                                        voiceStatus = "Transcripción completada"
                                    }
                                } else {
                                    if (voiceRecorder.startRecording() != null) {
                                        isRecording = true
                                        voiceStatus = "Grabando audio..."
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isTranscribing) "Transcribiendo..." else if (isRecording) "Detener" else "Grabar voz")
                        }
                        if (!audioPath.isNullOrBlank()) {
                            OutlinedButton(onClick = {
                                voiceStatus = "Reproduciendo..."
                                voiceRecorder.playAudio(audioPath!!) { voiceStatus = "Reproducción finalizada" }
                            }) { Text("Escuchar") }
                        }
                    }
                    if (voiceStatus.isNotBlank()) {
                        Text(voiceStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }

                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Título") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Contenido") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Etiquetas (separadas por coma)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (title.trim().isNotEmpty() || body.trim().isNotEmpty()) {
                    onSave(title.trim(), body.trim(), if (isVoice) "VOICE" else "TEXT", audioPath, durationSec, tags.trim())
                }
            }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (existing != null && existing.id != 0L) {
                    TextButton(onClick = onDelete) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = {
                    if (voiceRecorder.isCurrentlyRecording) voiceRecorder.cancelRecording()
                    voiceRecorder.stopPlayback()
                    onDismiss()
                }) { Text("Cancelar") }
            }
        }
    )
}

@Composable
private fun EditReminderDialog(
    existing: Reminder?,
    pickDate: (Calendar, (Long) -> Unit) -> Unit,
    pickTime: (Calendar, (Long) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onSave: (title: String, body: String, triggerAt: Long) -> Unit,
    onDelete: () -> Unit
) {
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var body by remember { mutableStateOf(existing?.body ?: "") }
    var triggerAtMs by remember {
        mutableLongStateOf(
            if (existing != null && existing.triggerAt > 0L) existing.triggerAt
            else System.currentTimeMillis() + 30L * 60_000L
        )
    }
    val dateFmt = remember { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()) }
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null || existing.id == 0L) "Nuevo recordatorio" else "Editar recordatorio") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Título") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Descripción") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cal = Calendar.getInstance().apply { timeInMillis = triggerAtMs }
                            pickDate(cal) { triggerAtMs = it }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(dateFmt.format(Date(triggerAtMs)), maxLines = 1) }

                    OutlinedButton(
                        onClick = {
                            val cal = Calendar.getInstance().apply { timeInMillis = triggerAtMs }
                            pickTime(cal) { triggerAtMs = it }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(timeFmt.format(Date(triggerAtMs)), maxLines = 1) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (title.trim().isNotEmpty() || body.trim().isNotEmpty()) {
                    onSave(title.trim(), body.trim(), triggerAtMs)
                }
            }) { Text("Guardar") }
        },
        dismissButton = {
            Row {
                if (existing != null && existing.id != 0L) {
                    TextButton(onClick = onDelete) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text("Cancelar") }
            }
        }
    )
}
