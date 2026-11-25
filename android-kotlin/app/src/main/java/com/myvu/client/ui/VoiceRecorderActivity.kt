package com.myvu.client.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.myvu.client.R
import com.myvu.client.ai.MeetingAiProcessor
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.errors.userMessage
import com.myvu.client.database.VoiceRecording
import com.myvu.client.database.VoiceRecordingRepository
import com.myvu.client.recorder.AudioPlayerManager
import com.myvu.client.recorder.MeetingAudioRecorder
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.components.MyvuSearchField
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class VoiceRecorderActivity : AppCompatActivity() {

    private lateinit var repository: VoiceRecordingRepository
    private lateinit var aiProcessor: MeetingAiProcessor
    private val playerManager = AudioPlayerManager()

    private var recordings by mutableStateOf<List<VoiceRecording>>(emptyList())
    private var availableTags by mutableStateOf<List<String>>(emptyList())
    private var categoryFilter by mutableStateOf("ALL")
    private var tagFilter by mutableStateOf("ALL")
    private var searchQuery by mutableStateOf("")
    private var playingPath by mutableStateOf<String?>(null)
    private var isPlaying by mutableStateOf(false)
    private var showLiveRecorder by mutableStateOf(false)

    private val audioPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            playerManager.stop()
            showLiveRecorder = true
        } else {
            Toast.makeText(this, "Se necesita permiso de micrófono para grabar", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LockScreenHelper.setupShowWhenLocked(this)

        repository = VoiceRecordingRepository(this)
        aiProcessor = MeetingAiProcessor(this)

        setupPlayerManager()

        if (intent.getStringExtra("CATEGORY") == VoiceRecording.CATEGORY_MEETING) {
            categoryFilter = VoiceRecording.CATEGORY_MEETING
        }
        if (intent.getBooleanExtra("AUTO_START_RECORDING", false)) {
            requestRecordAndOpen()
        }

        setContent {
            MyvuTheme {
                VoiceRecorderScreen(
                    recordings = recordings,
                    tags = availableTags,
                    categoryFilter = categoryFilter,
                    tagFilter = tagFilter,
                    searchQuery = searchQuery,
                    playingPath = playingPath,
                    isPlaying = isPlaying,
                    showLiveRecorder = showLiveRecorder,
                    onBack = { finish() },
                    onOpenDevices = { DeviceManagementBottomSheet.show(supportFragmentManager) },
                    onSearchChange = { q -> searchQuery = q; applyFilters() },
                    onCategoryChange = { cat -> categoryFilter = cat; applyFilters() },
                    onTagChange = { tag -> tagFilter = tag; applyFilters() },
                    onOpenRecording = { rec, autoProcess -> openDetailActivity(rec.id, autoProcess) },
                    onTogglePlay = { rec -> playerManager.togglePlayPause(rec.audioPath) },
                    onRename = { rec, title ->
                        rec.title = title
                        repository.updateRecording(rec)
                        loadData()
                        Toast.makeText(this, "Título actualizado", Toast.LENGTH_SHORT).show()
                    },
                    onDelete = { rec ->
                        if (playerManager.currentPath == rec.audioPath) playerManager.stop()
                        repository.deleteRecording(rec.id)
                        loadData()
                        Toast.makeText(this, "Grabación eliminada", Toast.LENGTH_SHORT).show()
                    },
                    onShare = { rec -> shareRecording(rec) },
                    onStartRecord = { requestRecordAndOpen() },
                    onDismissRecorder = { showLiveRecorder = false },
                    onRecordingSaved = { id ->
                        showLiveRecorder = false
                        loadData()
                        openDetailActivity(id, true)
                    },
                    repository = repository
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadData()
    }

    private fun requestRecordAndOpen() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            playerManager.stop()
            showLiveRecorder = true
        } else {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun setupPlayerManager() {
        playerManager.listener = object : AudioPlayerManager.Listener {
            override fun onPlaybackStarted(path: String, durationMs: Int) {
                playingPath = path; isPlaying = true
            }
            override fun onPlaybackProgress(currentMs: Int, durationMs: Int) {}
            override fun onPlaybackPaused() {
                playingPath = playerManager.currentPath; isPlaying = false
            }
            override fun onPlaybackResumed() {
                playingPath = playerManager.currentPath; isPlaying = true
            }
            override fun onPlaybackStopped() {
                playingPath = null; isPlaying = false
            }
            override fun onPlaybackCompleted() {
                playingPath = null; isPlaying = false
            }
            override fun onPlaybackError(message: String) {
                playingPath = null; isPlaying = false
                Toast.makeText(this@VoiceRecorderActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun loadData() {
        try {
            availableTags = repository.getAllTags()
            applyFilters()
        } catch (e: Throwable) {
            LogBus.error("VoiceRecorderActivity: Error in loadData", e)
        }
    }

    private fun applyFilters() {
        try {
            recordings = repository.searchRecordings(
                query = searchQuery.trim().ifBlank { null },
                tag = if (tagFilter == "ALL") null else tagFilter,
                category = if (categoryFilter == "ALL") null else categoryFilter
            )
        } catch (e: Throwable) {
            LogBus.error("VoiceRecorderActivity: Error in applyFilters", e)
        }
    }

    private fun openDetailActivity(id: Long, autoProcess: Boolean) {
        try {
            playerManager.stop()
            startActivity(Intent(this, RecordingDetailActivity::class.java).apply {
                putExtra(RecordingDetailActivity.EXTRA_RECORDING_ID, id)
                putExtra(RecordingDetailActivity.EXTRA_AUTO_PROCESS, autoProcess)
            })
        } catch (e: Throwable) {
            LogBus.error("VoiceRecorderActivity: Error opening detail activity", e)
            Toast.makeText(this, "Error al abrir la grabación. ${e.userMessage("VoiceRecorderActivity")}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareRecording(rec: VoiceRecording) {
        val text = buildString {
            append("${rec.title}\n\n")
            if (rec.summary.isNotBlank()) append("RESUMEN:\n${rec.summary}\n\n")
            if (rec.rawTranscript.isNotBlank()) append("TRANSCRIPCIÓN:\n${rec.rawTranscript}\n\n")
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, rec.title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "Compartir grabación"))
    }

    override fun onDestroy() {
        try { playerManager.stop() } catch (_: Throwable) {}
        if (::aiProcessor.isInitialized) aiProcessor.release()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceRecorderScreen(
    recordings: List<VoiceRecording>,
    tags: List<String>,
    categoryFilter: String,
    tagFilter: String,
    searchQuery: String,
    playingPath: String?,
    isPlaying: Boolean,
    showLiveRecorder: Boolean,
    onBack: () -> Unit,
    onOpenDevices: () -> Unit,
    onSearchChange: (String) -> Unit,
    onCategoryChange: (String) -> Unit,
    onTagChange: (String) -> Unit,
    onOpenRecording: (VoiceRecording, Boolean) -> Unit,
    onTogglePlay: (VoiceRecording) -> Unit,
    onRename: (VoiceRecording, String) -> Unit,
    onDelete: (VoiceRecording) -> Unit,
    onShare: (VoiceRecording) -> Unit,
    onStartRecord: () -> Unit,
    onDismissRecorder: () -> Unit,
    onRecordingSaved: (Long) -> Unit,
    repository: VoiceRecordingRepository
) {
    var pendingRename by remember { mutableStateOf<VoiceRecording?>(null) }
    var pendingDelete by remember { mutableStateOf<VoiceRecording?>(null) }

    Scaffold(
        topBar = {
            MyvuTopBar(
                title = "Grabadora IA",
                subtitle = "${recordings.size} grabaciones",
                onBack = onBack,
                actions = {
                    IconButton(onClick = onOpenDevices) {
                        Icon(painterResource(R.drawable.ic_bluetooth_device), contentDescription = "Dispositivos")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onStartRecord,
                icon = { Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(20.dp)) },
                text = { Text("Grabar") }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MyvuSearchField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = "Buscar por título, resumen o transcripción..."
            )

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "ALL" to "Todas",
                    VoiceRecording.CATEGORY_MEETING to "Reuniones",
                    VoiceRecording.CATEGORY_IDEA to "Ideas",
                    VoiceRecording.CATEGORY_CONVERSATION to "Conversaciones"
                ).forEach { (id, label) ->
                    FilterChip(
                        selected = categoryFilter == id,
                        onClick = { onCategoryChange(id) },
                        label = { Text(label) }
                    )
                }
            }

            if (tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = tagFilter == "ALL",
                        onClick = { onTagChange("ALL") },
                        label = { Text("Todos los tags") }
                    )
                    tags.forEach { tag ->
                        FilterChip(
                            selected = tagFilter == tag,
                            onClick = { onTagChange(if (tagFilter == tag) "ALL" else tag) },
                            label = { Text("#$tag") }
                        )
                    }
                }
            }

            if (recordings.isEmpty()) {
                EmptyStateCard(
                    title = "Sin grabaciones aún",
                    subtitle = "Graba una reunión, clase o nota de voz para obtener transcripción por hablantes, resumen y tareas.",
                    iconRes = R.drawable.ic_mic,
                    actionLabel = "Iniciar grabación",
                    onAction = onStartRecord
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(recordings, key = { it.id }) { rec ->
                        val activeThis = playingPath == rec.audioPath && isPlaying
                        RecordingItemCard(
                            rec = rec,
                            isPlayingThis = activeThis,
                            onOpen = { onOpenRecording(rec, false) },
                            onTogglePlay = { onTogglePlay(rec) },
                            onReAnalyze = { onOpenRecording(rec, true) },
                            onRename = { pendingRename = rec },
                            onShare = { onShare(rec) },
                            onDelete = { pendingDelete = rec }
                        )
                    }
                }
            }
        }
    }

    pendingRename?.let { rec ->
        var text by remember(rec.id) { mutableStateOf(rec.title) }
        AlertDialog(
            onDismissRequest = { pendingRename = null },
            title = { Text("Renombrar grabación") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("Nombre") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = text.trim()
                    if (trimmed.isNotBlank()) onRename(rec, trimmed)
                    pendingRename = null
                }) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { pendingRename = null }) { Text("Cancelar") } }
        )
    }

    pendingDelete?.let { rec ->
        ConfirmDialog(
            title = "Eliminar grabación",
            text = "¿Deseas eliminar '${rec.title.ifBlank { "Grabación #${rec.id}" }}'?",
            confirmLabel = "Eliminar",
            destructive = true,
            onConfirm = { onDelete(rec); pendingDelete = null },
            onDismiss = { pendingDelete = null }
        )
    }

    if (showLiveRecorder) {
        LiveRecorderModalSheet(
            repository = repository,
            onDismiss = onDismissRecorder,
            onSaved = onRecordingSaved
        )
    }
}

@Composable
private fun RecordingItemCard(
    rec: VoiceRecording,
    isPlayingThis: Boolean,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    onReAnalyze: () -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val sem = MyvuTheme.colors
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = rec.title.ifBlank { "Grabación #${rec.id}" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${rec.formattedDate()} • ${rec.formattedDuration()} • ${rec.category}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                StatusPill(
                    label = if (rec.summary.isNotBlank()) "Resumida" else "Sin resumen",
                    dotColor = if (rec.summary.isNotBlank()) sem.success else sem.warning
                )
            }

            if (rec.summary.isNotBlank() || rec.rawTranscript.isNotBlank()) {
                Text(
                    text = rec.summary.ifBlank { rec.rawTranscript },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onTogglePlay) {
                        if (isPlayingThis) {
                            Icon(painterResource(R.drawable.ic_pause), contentDescription = "Pausar", modifier = Modifier.size(20.dp))
                        } else {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "Reproducir")
                        }
                    }
                    IconButton(onClick = onReAnalyze) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Analizar con IA")
                    }
                    IconButton(onClick = onRename) {
                        Icon(Icons.Filled.Edit, contentDescription = "Renombrar")
                    }
                    IconButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, contentDescription = "Compartir")
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LiveRecorderModalSheet(
    repository: VoiceRecordingRepository,
    onDismiss: () -> Unit,
    onSaved: (Long) -> Unit
) {
    val ctx = LocalContext.current
    val recorder = remember { MeetingAudioRecorder(ctx) }
    var title by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(VoiceRecording.CATEGORY_MEETING) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isPaused by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val amplitudes = remember { mutableStateListOf<Int>() }

    DisposableEffect(Unit) {
        recorder.listener = object : MeetingAudioRecorder.Listener {
            override fun onRecordingStarted(file: File) {
                amplitudes.clear()
            }
            override fun onRecordingProgress(d: Long, amp: Int) {
                durationMs = d
                amplitudes.add(amp)
                if (amplitudes.size > 48) amplitudes.removeAt(0)
            }
            override fun onRecordingPaused() { isPaused = true }
            override fun onRecordingResumed() { isPaused = false }
            override fun onRecordingStopped(file: File, d: Long, sizeBytes: Long) {
                val catName = when (selectedCategory) {
                    VoiceRecording.CATEGORY_IDEA -> "Idea"
                    VoiceRecording.CATEGORY_CONVERSATION -> "Conversación"
                    else -> "Reunión"
                }
                val finalTitle = title.trim().ifBlank {
                    "$catName ${SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date())}"
                }
                val id = repository.createRecording(
                    VoiceRecording(
                        title = finalTitle,
                        audioPath = file.absolutePath,
                        durationMs = d,
                        fileSizeBytes = sizeBytes,
                        category = selectedCategory,
                        status = VoiceRecording.STATUS_READY,
                        tags = "audio,reunión"
                    )
                )
                if (id != -1L) onSaved(id) else onDismiss()
            }
            override fun onRecordingError(message: String, exception: Throwable?) {
                Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
            }
        }

        val startedFile = recorder.startRecording()
        if (startedFile == null) {
            Toast.makeText(ctx, "No se pudo iniciar el grabador de audio", Toast.LENGTH_SHORT).show()
            onDismiss()
        }

        onDispose {
            if (recorder.isCurrentlyRecording) recorder.cancelRecording()
        }
    }

    val totalSecs = durationMs / 1000L
    val timeLabel = String.format(Locale.US, "%02d:%02d", totalSecs / 60, totalSecs % 60)

    ModalBottomSheet(onDismissRequest = {
        recorder.cancelRecording()
        onDismiss()
    }) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            StatusPill(
                label = if (isPaused) "En pausa" else "Grabando",
                dotColor = if (isPaused) MyvuTheme.colors.warning else MaterialTheme.colorScheme.error
            )
            Text(timeLabel, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)

            val barColor = MaterialTheme.colorScheme.primary
            val trackColor = MaterialTheme.colorScheme.surfaceVariant
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
            ) {
                drawRoundRect(color = trackColor, cornerRadius = CornerRadius(12.dp.toPx()))
                val count = amplitudes.size.coerceAtLeast(1)
                val barW = (size.width - 24f) / 48f
                val gap = barW * 0.3f
                amplitudes.forEachIndexed { idx, amp ->
                    val norm = (amp.toFloat() / 32767f).coerceIn(0.08f, 1f)
                    val h = norm * (size.height * 0.78f)
                    val x = 12f + idx * barW
                    val y = (size.height - h) / 2f
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(x, y),
                        size = Size((barW - gap).coerceAtLeast(2f), h),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                label = { Text("Título (opcional)") },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    VoiceRecording.CATEGORY_MEETING to "Reunión",
                    VoiceRecording.CATEGORY_IDEA to "Idea",
                    VoiceRecording.CATEGORY_CONVERSATION to "Conversación"
                ).forEach { (cat, label) ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(label) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { recorder.cancelRecording(); onDismiss() },
                    modifier = Modifier.weight(1f)
                ) { Text("Cancelar") }

                OutlinedButton(
                    onClick = {
                        if (recorder.isCurrentlyPaused) recorder.resumeRecording()
                        else recorder.pauseRecording()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (isPaused) "Reanudar" else "Pausar") }

                Button(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        recorder.stopRecording()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.weight(1f)
                ) { Text("Guardar") }
            }
        }
    }
}
