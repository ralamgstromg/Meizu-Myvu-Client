package com.myvu.client.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.myvu.client.R
import com.myvu.client.ai.MeetingAiProcessor
import com.myvu.client.app.AppLayer
import com.myvu.client.core.DocumentExtractor
import com.myvu.client.core.LogBus
import com.myvu.client.core.MarkdownUtils
import com.myvu.client.core.errors.userMessage
import com.myvu.client.database.Attachment
import com.myvu.client.database.VoiceRecording
import com.myvu.client.database.VoiceRecordingRepository
import com.myvu.client.recorder.AudioPlayerManager
import com.myvu.client.service.MyvuService
import com.myvu.client.ui.common.AiQaChatSection
import com.myvu.client.ui.common.AttachmentsSection
import com.myvu.client.ui.common.DetailQaMessage
import com.myvu.client.ui.common.MindMapSection
import com.myvu.client.ui.common.TaskChecklistSection
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.ProgressBanner
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.Locale

class RecordingDetailActivity : AppCompatActivity(), AudioPlayerManager.Listener {

    private var recordingId: Long = -1L
    private lateinit var repository: VoiceRecordingRepository
    private lateinit var aiProcessor: MeetingAiProcessor
    private val playerManager = AudioPlayerManager()

    private var recording by mutableStateOf<VoiceRecording?>(null)
    private var selectedTab by mutableIntStateOf(0)
    private var processingStage by mutableStateOf<String?>(null)

    private var isPlaying by mutableStateOf(false)
    private var currentMs by mutableIntStateOf(0)
    private var totalMs by mutableIntStateOf(0)
    private var speedIdx by mutableIntStateOf(0)
    private val speedOptions = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)
    private val speedLabels = arrayOf("1.0x", "1.25x", "1.5x", "2.0x")

    private var showEditTitle by mutableStateOf(false)
    private var showConfirmDelete by mutableStateOf(false)

    private val qaMessages = mutableStateListOf<DetailQaMessage>()
    private var qaQuestion by mutableStateOf("")
    private var qaSending by mutableStateOf(false)

    private var pendingPhotoFile: File? = null

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = pendingPhotoFile
        if (success && file != null && file.exists() && file.length() > 0) {
            lifecycleScope.launch {
                try {
                    addAttachment(DocumentExtractor.processPhotoFile(this@RecordingDetailActivity, file))
                } catch (e: Exception) {
                    LogBus.error("RecordingDetailActivity: Error processing photo", e)
                    Toast.makeText(this@RecordingDetailActivity, e.userMessage("RecordingDetailActivity"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val pickDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    addAttachment(DocumentExtractor.processUriAttachment(this@RecordingDetailActivity, uri))
                } catch (e: Exception) {
                    LogBus.error("RecordingDetailActivity: Error picking document", e)
                    Toast.makeText(this@RecordingDetailActivity, e.userMessage("RecordingDetailActivity"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        try {
            recordingId = intent.getLongExtra(EXTRA_RECORDING_ID, -1L)
            if (recordingId == -1L) {
                Toast.makeText(this, "ID de grabación inválido", Toast.LENGTH_SHORT).show()
                finish()
                return
            }

            repository = VoiceRecordingRepository(this)
            aiProcessor = MeetingAiProcessor(this)
            playerManager.listener = this

            if (!loadRecordingData()) return

            setContent {
                val rec = recording
                val displayTitle = rec?.title.orEmpty().ifBlank { "Grabación #$recordingId" }
                val totalLabel = if (totalMs > 0) formatMs(totalMs) else rec?.formattedDuration().orEmpty()

                MyvuTheme {
                    RecordingDetailScreen(
                        title = displayTitle,
                        subtitle = "${rec?.category.orEmpty()} • ${rec?.formattedDuration().orEmpty()}",
                        dateLabel = rec?.formattedDate().orEmpty(),
                        tags = rec?.tags.orEmpty(),
                        transcriptText = buildTranscriptDisplay(rec),
                        summaryText = MarkdownUtils.sanitizeToMarkdown(rec?.summary.orEmpty()),
                        actionItemsJson = rec?.actionItems.orEmpty(),
                        mindmapData = rec?.mindmapData.orEmpty(),
                        attachments = rec?.getAttachments().orEmpty(),
                        selectedTab = selectedTab,
                        processingStage = processingStage,
                        isPlaying = isPlaying,
                        currentMs = currentMs,
                        totalMs = totalMs,
                        currentLabel = formatMs(currentMs),
                        totalLabel = totalLabel,
                        speedLabel = speedLabels[speedIdx],
                        qaMessages = qaMessages,
                        qaQuestion = qaQuestion,
                        qaSending = qaSending,
                        onBack = { finish() },
                        onTabSelect = { selectedTab = it },
                        onEditTitle = { showEditTitle = true },
                        onAnalyzeAi = ::startAiProcessing,
                        onSendToGlasses = ::sendToGlasses,
                        onShare = ::shareContent,
                        onDelete = { showConfirmDelete = true },
                        onTogglePlay = { rec?.let { playerManager.togglePlayPause(it.audioPath) } },
                        onRewind5s = { playerManager.seekTo((currentMs - 5000).coerceAtLeast(0)) },
                        onForward5s = { playerManager.seekTo((currentMs + 5000).coerceAtMost(totalMs.coerceAtLeast(0))) },
                        onSeek = { targetMs -> currentMs = targetMs; playerManager.seekTo(targetMs) },
                        onCycleSpeed = {
                            speedIdx = (speedIdx + 1) % speedOptions.size
                            playerManager.setSpeed(speedOptions[speedIdx])
                        },
                        onTakePhoto = ::launchCamera,
                        onPickFile = ::launchFilePicker,
                        onRemoveAttachment = ::removeAttachment,
                        onAskAboutAttachment = { q -> selectedTab = 4; qaQuestion = q },
                        onTasksJsonChanged = { updated ->
                            recording?.let {
                                it.actionItems = updated
                                repository.updateRecording(it)
                                loadRecordingData()
                            }
                        },
                        onQaQuestionChange = { qaQuestion = it },
                        onSendQa = ::sendQaQuestion
                    )

                    if (showEditTitle) {
                        var titleEdit by remember(displayTitle) { mutableStateOf(rec?.title.orEmpty()) }
                        AlertDialog(
                            onDismissRequest = { showEditTitle = false },
                            title = { Text("Editar título") },
                            text = {
                                OutlinedTextField(
                                    value = titleEdit,
                                    onValueChange = { titleEdit = it },
                                    singleLine = true,
                                    label = { Text("Título") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    recording?.let {
                                        it.title = titleEdit.trim()
                                        repository.updateRecording(it)
                                        loadRecordingData()
                                    }
                                    showEditTitle = false
                                }) { Text("Guardar") }
                            },
                            dismissButton = { TextButton(onClick = { showEditTitle = false }) { Text("Cancelar") } }
                        )
                    }

                    if (showConfirmDelete) {
                        ConfirmDialog(
                            title = "Eliminar grabación",
                            text = "¿Deseas eliminar esta grabación y su audio? Esta acción no se puede deshacer.",
                            confirmLabel = "Eliminar",
                            destructive = true,
                            onConfirm = {
                                playerManager.stop()
                                repository.deleteRecording(recordingId)
                                Toast.makeText(this@RecordingDetailActivity, "Grabación eliminada", Toast.LENGTH_SHORT).show()
                                showConfirmDelete = false
                                finish()
                            },
                            onDismiss = { showConfirmDelete = false }
                        )
                    }
                }
            }

            val autoProcess = intent.getBooleanExtra(EXTRA_AUTO_PROCESS, false)
            if (autoProcess || (recording?.summary.isNullOrBlank() && recording?.rawTranscript.isNullOrBlank())) {
                startAiProcessing()
            }
        } catch (e: Throwable) {
            LogBus.error("RecordingDetailActivity: Fatal error in onCreate", e)
            Toast.makeText(this, "Error al abrir la grabación. ${e.userMessage("RecordingDetailActivity")}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun loadRecordingData(): Boolean {
        val rec = repository.getRecordingById(recordingId) ?: run {
            Toast.makeText(this, "Grabación no encontrada", Toast.LENGTH_SHORT).show()
            finish()
            return false
        }
        recording = rec
        if (totalMs == 0 && rec.durationMs > 0L) {
            totalMs = rec.durationMs.toInt()
        }
        return true
    }

    private fun buildTranscriptDisplay(rec: VoiceRecording?): String {
        if (rec == null) return ""
        val diarizedJson = rec.diarizedTranscript
        if (diarizedJson.isNotBlank() && diarizedJson.startsWith("[")) {
            try {
                val array = JSONArray(diarizedJson)
                if (array.length() > 0) {
                    return buildString {
                        for (i in 0 until array.length()) {
                            val turn = array.getJSONObject(i)
                            val speaker = turn.optString("speaker", "Hablante")
                            val text = turn.optString("text", "")
                            val startMs = turn.optInt("startMs", 0)
                            appendLine("$speaker (${formatMs(startMs)}):")
                            appendLine(text)
                            appendLine()
                        }
                    }.trim()
                }
            } catch (e: Exception) {
                LogBus.warn("RecordingDetailActivity: Error parsing diarized transcript: ${e.message}")
            }
        }
        return rec.rawTranscript.ifBlank { "Transcripción no disponible." }
    }

    private fun launchCamera() {
        try {
            val photosDir = File(getExternalFilesDir(null), "attachments").apply { mkdirs() }
            val photoFile = File(photosDir, "IMG_${System.currentTimeMillis()}.jpg")
            pendingPhotoFile = photoFile
            val photoUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            takePhotoLauncher.launch(photoUri)
        } catch (e: Exception) {
            LogBus.error("RecordingDetailActivity: Failed to launch camera", e)
            Toast.makeText(this, e.userMessage("RecordingDetailActivity"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchFilePicker() {
        try {
            pickDocumentLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-excel",
                    "text/plain",
                    "text/markdown",
                    "text/csv",
                    "application/json",
                    "image/*"
                )
            )
        } catch (e: Exception) {
            LogBus.error("RecordingDetailActivity: Failed to launch file picker", e)
            Toast.makeText(this, e.userMessage("RecordingDetailActivity"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun addAttachment(attachment: Attachment) {
        val rec = recording ?: return
        val list = rec.getAttachments().toMutableList().apply { add(attachment) }
        rec.attachmentsJson = Attachment.listToJson(list)
        repository.updateAttachments(rec.id, rec.attachmentsJson)
        loadRecordingData()
        Toast.makeText(this, "Adjunto añadido: ${attachment.fileName}", Toast.LENGTH_SHORT).show()
    }

    private fun removeAttachment(attachment: Attachment) {
        val rec = recording ?: return
        val list = rec.getAttachments().toMutableList().apply { removeAll { it.id == attachment.id } }
        rec.attachmentsJson = Attachment.listToJson(list)
        repository.updateAttachments(rec.id, rec.attachmentsJson)
        loadRecordingData()
    }

    private fun startAiProcessing() {
        processingStage = "Analizando con IA..."
        aiProcessor.processFullMeeting(
            recordingId = recordingId,
            onProgress = { stage -> runOnUiThread { processingStage = stage } },
            callback = { result ->
                runOnUiThread {
                    processingStage = null
                    val updated = result.getOrNull()
                    if (updated != null) {
                        recording = updated
                        Toast.makeText(this, "Análisis de grabación completado", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Error: ${result.exceptionOrNull()?.message ?: "desconocido"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }

    private fun sendQaQuestion() {
        val q = qaQuestion.trim()
        val rec = recording ?: return
        if (q.isBlank()) return
        qaQuestion = ""
        qaMessages.add(DetailQaMessage(isUser = true, text = q))
        qaSending = true
        aiProcessor.askQuestionAboutRecording(rec, q) { res ->
            runOnUiThread {
                qaSending = false
                qaMessages.add(
                    DetailQaMessage(
                        isUser = false,
                        text = res.getOrNull() ?: "No se pudo obtener respuesta. Verifica tu proveedor de IA."
                    )
                )
            }
        }
    }

    private fun sendToGlasses() {
        val rec = recording ?: return
        val summary = rec.summary.ifBlank { rec.rawTranscript }
        if (summary.isBlank()) {
            Toast.makeText(this, "No hay contenido para enviar", Toast.LENGTH_SHORT).show()
            return
        }
        val title = rec.title.ifBlank { "Reunión Myvu" }
        val fullPrompterText = buildString {
            if (rec.summary.isNotBlank()) {
                appendLine("=== RESUMEN REUNIÓN ===")
                appendLine(rec.summary)
                appendLine()
            }
            if (rec.actionItems.isNotBlank() && rec.actionItems != "[]") {
                appendLine("=== COMPROMISOS / TAREAS ===")
                try {
                    val arr = JSONArray(rec.actionItems)
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        append("• ${obj.optString("task").ifBlank { obj.optString("text") }}")
                        val owner = obj.optString("owner")
                        val deadline = obj.optString("deadline")
                        if (owner.isNotBlank()) append(" ($owner)")
                        if (deadline.isNotBlank()) append(" [$deadline]")
                        appendLine()
                    }
                } catch (_: Exception) {
                    appendLine(rec.actionItems)
                }
                appendLine()
            }
            if (rec.rawTranscript.isNotBlank()) {
                appendLine("=== TRANSCRIPCIÓN ===")
                appendLine(rec.rawTranscript)
            }
        }.trim()

        try {
            val conn = MyvuService.activeConnection()
            if (conn != null) {
                conn.openTeleprompter(fullPrompterText, title)
                Toast.makeText(this, "Proyectando en las gafas (Teleprompter)", Toast.LENGTH_SHORT).show()
            } else {
                AppLayer.sendNotification(title = "Grabación: $title", body = summary)
                Toast.makeText(this, "Notificación enviada a las gafas Myvu", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            LogBus.error("RecordingDetailActivity: Failed to send to glasses", e)
            Toast.makeText(this, e.userMessage("RecordingDetailActivity"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareContent() {
        val rec = recording ?: return
        val shareText = buildString {
            appendLine(rec.title.ifBlank { "Grabación de audio" })
            appendLine("${rec.formattedDate()} • ${rec.formattedDuration()}")
            appendLine("-------------------")
            if (rec.summary.isNotBlank()) {
                appendLine("Resumen:")
                appendLine(rec.summary)
                appendLine()
            }
            if (rec.rawTranscript.isNotBlank()) {
                appendLine("Transcripción:")
                appendLine(rec.rawTranscript)
            }
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }, "Compartir con..."))
    }

    override fun onPlaybackStarted(path: String, durationMs: Int) {
        runOnUiThread { isPlaying = true; totalMs = durationMs }
    }
    override fun onPlaybackProgress(curMs: Int, durMs: Int) {
        runOnUiThread { currentMs = curMs; if (durMs > 0) totalMs = durMs }
    }
    override fun onPlaybackPaused() { runOnUiThread { isPlaying = false } }
    override fun onPlaybackResumed() { runOnUiThread { isPlaying = true } }
    override fun onPlaybackStopped() { runOnUiThread { isPlaying = false; currentMs = 0 } }
    override fun onPlaybackCompleted() { runOnUiThread { isPlaying = false; currentMs = 0 } }
    override fun onPlaybackError(message: String) {
        runOnUiThread { isPlaying = false; Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    private fun formatMs(ms: Int): String {
        val totalSec = ms.coerceAtLeast(0) / 1000
        return String.format(Locale.US, "%02d:%02d", totalSec / 60, totalSec % 60)
    }

    override fun onDestroy() {
        super.onDestroy()
        playerManager.stop()
        if (::aiProcessor.isInitialized) aiProcessor.release()
    }

    companion object {
        const val EXTRA_RECORDING_ID = "EXTRA_RECORDING_ID"
        const val EXTRA_AUTO_PROCESS = "EXTRA_AUTO_PROCESS"
    }
}

@Composable
private fun RecordingDetailScreen(
    title: String,
    subtitle: String,
    dateLabel: String,
    tags: String,
    transcriptText: String,
    summaryText: String,
    actionItemsJson: String,
    mindmapData: String,
    attachments: List<Attachment>,
    selectedTab: Int,
    processingStage: String?,
    isPlaying: Boolean,
    currentMs: Int,
    totalMs: Int,
    currentLabel: String,
    totalLabel: String,
    speedLabel: String,
    qaMessages: List<DetailQaMessage>,
    qaQuestion: String,
    qaSending: Boolean,
    onBack: () -> Unit,
    onTabSelect: (Int) -> Unit,
    onEditTitle: () -> Unit,
    onAnalyzeAi: () -> Unit,
    onSendToGlasses: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onTogglePlay: () -> Unit,
    onRewind5s: () -> Unit,
    onForward5s: () -> Unit,
    onSeek: (Int) -> Unit,
    onCycleSpeed: () -> Unit,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    onRemoveAttachment: (Attachment) -> Unit,
    onAskAboutAttachment: (String) -> Unit,
    onTasksJsonChanged: (String) -> Unit,
    onQaQuestionChange: (String) -> Unit,
    onSendQa: () -> Unit
) {
    Scaffold(
        topBar = {
            MyvuTopBar(
                title = title,
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    IconButton(onClick = onAnalyzeAi) { Icon(Icons.Filled.Refresh, contentDescription = "Analizar con IA") }
                    IconButton(onClick = onSendToGlasses) { Icon(painterResource(R.drawable.ic_glasses), contentDescription = "Enviar a gafas") }
                    IconButton(onClick = onShare) { Icon(Icons.Filled.Share, contentDescription = "Compartir") }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Filled.Delete, contentDescription = "Eliminar", tint = MaterialTheme.colorScheme.error)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(dateLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (tags.isNotBlank()) {
                            StatusPill(label = tags, dotColor = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    IconButton(onClick = onEditTitle) { Icon(Icons.Filled.Edit, contentDescription = "Editar título") }
                }

                // Tarjeta de reproductor de audio
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val maxRange = totalMs.coerceAtLeast(1).toFloat()
                        Slider(
                            value = currentMs.coerceIn(0, totalMs.coerceAtLeast(1)).toFloat(),
                            onValueChange = { onSeek(it.toInt()) },
                            valueRange = 0f..maxRange,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(currentLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onRewind5s) {
                                    Icon(painterResource(R.drawable.ic_rewind_5), contentDescription = "Retroceder 5s", modifier = Modifier.size(22.dp))
                                }
                                FilledIconButton(onClick = onTogglePlay) {
                                    if (isPlaying) {
                                        Icon(painterResource(R.drawable.ic_pause), contentDescription = "Pausar", modifier = Modifier.size(22.dp))
                                    } else {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = "Reproducir")
                                    }
                                }
                                IconButton(onClick = onForward5s) {
                                    Icon(painterResource(R.drawable.ic_forward_5), contentDescription = "Avanzar 5s", modifier = Modifier.size(22.dp))
                                }
                                OutlinedButton(onClick = onCycleSpeed) { Text(speedLabel) }
                            }
                            Text(totalLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                processingStage?.let { ProgressBanner(it) }
            }

            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
                listOf("Transcripción", "Resumen", "Tareas", "Mapa mental", "Preguntar IA").forEachIndexed { idx, label ->
                    Tab(selected = selectedTab == idx, onClick = { onTabSelect(idx) }, text = { Text(label) })
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    0 -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Text(transcriptText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(14.dp))
                        }
                        AttachmentsSection(
                            attachments = attachments,
                            onTakePhoto = onTakePhoto,
                            onPickFile = onPickFile,
                            onRemove = onRemoveAttachment,
                            onAskAbout = onAskAboutAttachment
                        )
                    }
                    1 -> {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Text(
                                text = summaryText.ifBlank { "Aún no se ha generado un resumen. Toca analizar para procesarlo con IA." },
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                    2 -> {
                        TaskChecklistSection(
                            actionItemsJson = actionItemsJson,
                            defaultCategory = "Grabaciones",
                            onTasksJsonChanged = onTasksJsonChanged
                        )
                    }
                    3 -> {
                        MindMapSection(title = title, mindmapData = mindmapData)
                    }
                    4 -> {
                        AiQaChatSection(
                            messages = qaMessages.toList(),
                            questionText = qaQuestion,
                            isSending = qaSending,
                            onQuestionChange = onQaQuestionChange,
                            onSend = onSendQa
                        )
                    }
                }
            }
        }
    }
}
