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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.myvu.client.ai.NoteAiProcessor
import com.myvu.client.app.AppLayer
import com.myvu.client.core.DocumentExtractor
import com.myvu.client.core.LogBus
import com.myvu.client.core.MarkdownUtils
import com.myvu.client.core.errors.userMessage
import com.myvu.client.database.Attachment
import com.myvu.client.database.Note
import com.myvu.client.database.NoteRepository
import com.myvu.client.database.Reminder
import com.myvu.client.database.ReminderRepository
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

class NoteDetailActivity : AppCompatActivity() {

    private var itemType: String = TYPE_NOTE
    private var itemId: Long = -1L

    private lateinit var noteRepo: NoteRepository
    private lateinit var reminderRepo: ReminderRepository
    private lateinit var aiProcessor: NoteAiProcessor

    private var currentNote by mutableStateOf<Note?>(null)
    private var currentReminder by mutableStateOf<Reminder?>(null)
    private var selectedTab by mutableIntStateOf(0)
    private var processingStage by mutableStateOf<String?>(null)

    private var showEditTitle by mutableStateOf(false)
    private var showEditBody by mutableStateOf(false)
    private var showEditTags by mutableStateOf(false)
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
                    addAttachment(DocumentExtractor.processPhotoFile(this@NoteDetailActivity, file))
                } catch (e: Exception) {
                    LogBus.error("NoteDetailActivity: Error processing photo", e)
                    Toast.makeText(this@NoteDetailActivity, e.userMessage("NoteDetailActivity"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val pickDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                try {
                    addAttachment(DocumentExtractor.processUriAttachment(this@NoteDetailActivity, uri))
                } catch (e: Exception) {
                    LogBus.error("NoteDetailActivity: Error picking document", e)
                    Toast.makeText(this@NoteDetailActivity, e.userMessage("NoteDetailActivity"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        try {
            itemType = intent.getStringExtra(EXTRA_ITEM_TYPE) ?: TYPE_NOTE
            itemId = intent.getLongExtra(EXTRA_ITEM_ID, -1L)

            noteRepo = NoteRepository(this)
            reminderRepo = ReminderRepository(this)
            aiProcessor = NoteAiProcessor(this)

            if (!loadData()) return

            setContent {
                val title = if (itemType == TYPE_NOTE) currentNote?.title.orEmpty().ifBlank { "Nota #$itemId" }
                else currentReminder?.title.orEmpty().ifBlank { "Recordatorio #$itemId" }
                val dateLabel = if (itemType == TYPE_NOTE) currentNote?.formattedDate().orEmpty()
                else "Vence: ${currentReminder?.formattedTriggerDate().orEmpty()}"
                val tags = if (itemType == TYPE_NOTE) currentNote?.tags.orEmpty() else currentReminder?.tags.orEmpty()
                val body = if (itemType == TYPE_NOTE) currentNote?.body.orEmpty() else currentReminder?.body.orEmpty()
                val summary = if (itemType == TYPE_NOTE) currentNote?.summary.orEmpty() else currentReminder?.summary.orEmpty()
                val actionItems = if (itemType == TYPE_NOTE) currentNote?.actionItems.orEmpty() else currentReminder?.actionItems.orEmpty()
                val mindmap = if (itemType == TYPE_NOTE) currentNote?.mindmapData.orEmpty() else currentReminder?.mindmapData.orEmpty()
                val attachments = if (itemType == TYPE_NOTE) currentNote?.getAttachments().orEmpty() else currentReminder?.getAttachments().orEmpty()

                MyvuTheme {
                    NoteDetailScreen(
                        isNote = itemType == TYPE_NOTE,
                        title = title,
                        dateLabel = dateLabel,
                        tags = tags,
                        body = body,
                        summary = MarkdownUtils.sanitizeToMarkdown(summary),
                        actionItemsJson = actionItems,
                        mindmapData = mindmap,
                        attachments = attachments,
                        selectedTab = selectedTab,
                        processingStage = processingStage,
                        qaMessages = qaMessages,
                        qaQuestion = qaQuestion,
                        qaSending = qaSending,
                        onBack = { finish() },
                        onTabSelect = { selectedTab = it },
                        onEditTitle = { showEditTitle = true },
                        onEditBody = { showEditBody = true },
                        onEditTags = { showEditTags = true },
                        onAnalyzeAi = ::startAiProcessing,
                        onSendToGlasses = ::sendToGlasses,
                        onShare = ::shareContent,
                        onDelete = { showConfirmDelete = true },
                        onTakePhoto = ::launchCamera,
                        onPickFile = ::launchFilePicker,
                        onRemoveAttachment = ::removeAttachment,
                        onAskAboutAttachment = { q -> selectedTab = 4; qaQuestion = q },
                        onTasksJsonChanged = ::updateTasksJson,
                        onQaQuestionChange = { qaQuestion = it },
                        onSendQa = ::sendQaQuestion
                    )

                    if (showEditTitle) {
                        SingleFieldEditDialog(
                            dialogTitle = "Editar título",
                            initialValue = if (itemType == TYPE_NOTE) currentNote?.title.orEmpty() else currentReminder?.title.orEmpty(),
                            label = "Título",
                            minLines = 1,
                            onDismiss = { showEditTitle = false },
                            onSave = { v ->
                                if (itemType == TYPE_NOTE) {
                                    currentNote?.let { it.title = v; noteRepo.update(it) }
                                } else {
                                    currentReminder?.let { it.title = v; reminderRepo.update(it) }
                                }
                                loadData()
                                showEditTitle = false
                            }
                        )
                    }

                    if (showEditBody) {
                        SingleFieldEditDialog(
                            dialogTitle = "Editar contenido",
                            initialValue = if (itemType == TYPE_NOTE) currentNote?.body.orEmpty() else currentReminder?.body.orEmpty(),
                            label = "Contenido",
                            minLines = 5,
                            onDismiss = { showEditBody = false },
                            onSave = { v ->
                                if (itemType == TYPE_NOTE) {
                                    currentNote?.let { it.body = v; noteRepo.update(it) }
                                } else {
                                    currentReminder?.let { it.body = v; reminderRepo.update(it) }
                                }
                                loadData()
                                showEditBody = false
                            }
                        )
                    }

                    if (showEditTags) {
                        SingleFieldEditDialog(
                            dialogTitle = "Editar etiquetas",
                            initialValue = if (itemType == TYPE_NOTE) currentNote?.tags.orEmpty() else currentReminder?.tags.orEmpty(),
                            label = "Etiquetas separadas por coma",
                            minLines = 1,
                            onDismiss = { showEditTags = false },
                            onSave = { v ->
                                if (itemType == TYPE_NOTE) {
                                    currentNote?.let { it.tags = v; noteRepo.update(it) }
                                } else {
                                    currentReminder?.let { it.tags = v; reminderRepo.update(it) }
                                }
                                loadData()
                                showEditTags = false
                            }
                        )
                    }

                    if (showConfirmDelete) {
                        ConfirmDialog(
                            title = "Eliminar ${if (itemType == TYPE_NOTE) "nota" else "recordatorio"}",
                            text = "¿Estás seguro de eliminar este elemento? Esta acción no se puede deshacer.",
                            confirmLabel = "Eliminar",
                            destructive = true,
                            onConfirm = {
                                if (itemType == TYPE_NOTE) noteRepo.delete(itemId) else reminderRepo.deleteReminder(itemId)
                                Toast.makeText(this@NoteDetailActivity, "Elemento eliminado", Toast.LENGTH_SHORT).show()
                                showConfirmDelete = false
                                finish()
                            },
                            onDismiss = { showConfirmDelete = false }
                        )
                    }
                }
            }

            if (intent.getBooleanExtra(EXTRA_AUTO_PROCESS, false)) {
                startAiProcessing()
            }
        } catch (e: Throwable) {
            LogBus.error("NoteDetailActivity: Fatal error in onCreate", e)
            Toast.makeText(this, "Error al abrir el detalle. ${e.userMessage("NoteDetailActivity")}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun loadData(): Boolean {
        if (itemType == TYPE_NOTE) {
            val n = noteRepo.getById(itemId) ?: run {
                Toast.makeText(this, "Nota no encontrada", Toast.LENGTH_SHORT).show()
                finish()
                return false
            }
            currentNote = n
        } else {
            val r = reminderRepo.getReminder(itemId) ?: run {
                Toast.makeText(this, "Recordatorio no encontrado", Toast.LENGTH_SHORT).show()
                finish()
                return false
            }
            currentReminder = r
        }
        return true
    }

    private fun updateTasksJson(updatedJson: String) {
        if (itemType == TYPE_NOTE) {
            currentNote?.let { it.actionItems = updatedJson; noteRepo.update(it) }
        } else {
            currentReminder?.let { it.actionItems = updatedJson; reminderRepo.update(it) }
        }
        loadData()
    }

    private fun launchCamera() {
        try {
            val photosDir = File(getExternalFilesDir(null), "attachments").apply { mkdirs() }
            val photoFile = File(photosDir, "IMG_${System.currentTimeMillis()}.jpg")
            pendingPhotoFile = photoFile
            val photoUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", photoFile)
            takePhotoLauncher.launch(photoUri)
        } catch (e: Exception) {
            LogBus.error("NoteDetailActivity: Failed to launch camera", e)
            Toast.makeText(this, e.userMessage("NoteDetailActivity"), Toast.LENGTH_SHORT).show()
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
            LogBus.error("NoteDetailActivity: Failed to launch file picker", e)
            Toast.makeText(this, e.userMessage("NoteDetailActivity"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun addAttachment(attachment: Attachment) {
        if (itemType == TYPE_NOTE) {
            val note = currentNote ?: return
            val list = note.getAttachments().toMutableList().apply { add(attachment) }
            note.attachmentsJson = Attachment.listToJson(list)
            noteRepo.updateAttachments(note.id, note.attachmentsJson)
        } else {
            val rem = currentReminder ?: return
            val list = rem.getAttachments().toMutableList().apply { add(attachment) }
            rem.attachmentsJson = Attachment.listToJson(list)
            reminderRepo.updateAttachments(rem.id, rem.attachmentsJson)
        }
        loadData()
        Toast.makeText(this, "Adjunto añadido: ${attachment.fileName}", Toast.LENGTH_SHORT).show()
    }

    private fun removeAttachment(attachment: Attachment) {
        if (itemType == TYPE_NOTE) {
            val note = currentNote ?: return
            val list = note.getAttachments().toMutableList().apply { removeAll { it.id == attachment.id } }
            note.attachmentsJson = Attachment.listToJson(list)
            noteRepo.updateAttachments(note.id, note.attachmentsJson)
        } else {
            val rem = currentReminder ?: return
            val list = rem.getAttachments().toMutableList().apply { removeAll { it.id == attachment.id } }
            rem.attachmentsJson = Attachment.listToJson(list)
            reminderRepo.updateAttachments(rem.id, rem.attachmentsJson)
        }
        loadData()
    }

    private fun startAiProcessing() {
        processingStage = "Analizando con IA..."
        if (itemType == TYPE_NOTE) {
            val note = currentNote ?: return
            aiProcessor.processNote(
                noteId = note.id,
                onProgress = { status -> runOnUiThread { processingStage = status } },
                callback = { result ->
                    runOnUiThread {
                        processingStage = null
                        val updated = result.getOrNull()
                        if (updated != null) {
                            currentNote = updated
                            Toast.makeText(this, "Análisis completado con IA", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Error: ${result.exceptionOrNull()?.message ?: "desconocido"}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            )
        } else {
            val rem = currentReminder ?: return
            aiProcessor.processReminder(
                reminderId = rem.id,
                onProgress = { status -> runOnUiThread { processingStage = status } },
                callback = { result ->
                    runOnUiThread {
                        processingStage = null
                        val updated = result.getOrNull()
                        if (updated != null) {
                            currentReminder = updated
                            Toast.makeText(this, "Análisis completado con IA", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Error: ${result.exceptionOrNull()?.message ?: "desconocido"}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            )
        }
    }

    private fun sendQaQuestion() {
        val q = qaQuestion.trim()
        if (q.isBlank()) return
        qaQuestion = ""
        qaMessages.add(DetailQaMessage(isUser = true, text = q))
        qaSending = true

        val onDone: (Result<String>) -> Unit = { res ->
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

        if (itemType == TYPE_NOTE) {
            currentNote?.let { aiProcessor.askQuestionAboutNote(it, q, onDone) }
                ?: run { qaSending = false }
        } else {
            currentReminder?.let { aiProcessor.askQuestionAboutReminder(it, q, onDone) }
                ?: run { qaSending = false }
        }
    }

    private fun sendToGlasses() {
        val title = (if (itemType == TYPE_NOTE) currentNote?.title.orEmpty() else currentReminder?.title.orEmpty()).ifBlank { "Nota Myvu" }
        val body = if (itemType == TYPE_NOTE) currentNote?.body.orEmpty() else currentReminder?.body.orEmpty()
        val summary = if (itemType == TYPE_NOTE) currentNote?.summary.orEmpty() else currentReminder?.summary.orEmpty()
        val actionItems = if (itemType == TYPE_NOTE) currentNote?.actionItems.orEmpty() else currentReminder?.actionItems.orEmpty()

        val fullPrompterText = buildString {
            if (summary.isNotBlank()) {
                appendLine("=== RESUMEN IA ===")
                appendLine(summary)
                appendLine()
            }
            if (actionItems.isNotBlank() && actionItems != "[]") {
                appendLine("=== TAREAS Y ACCIONES ===")
                try {
                    val arr = JSONArray(actionItems)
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
                    appendLine(actionItems)
                }
                appendLine()
            }
            if (body.isNotBlank()) {
                appendLine("=== CONTENIDO ===")
                appendLine(body)
            }
        }.trim()

        if (fullPrompterText.isBlank()) {
            Toast.makeText(this, "No hay contenido para enviar", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val conn = MyvuService.activeConnection()
            if (conn != null) {
                conn.openTeleprompter(fullPrompterText, title)
                Toast.makeText(this, "Proyectando en las gafas (Teleprompter)", Toast.LENGTH_SHORT).show()
            } else {
                AppLayer.sendNotification(
                    title = if (itemType == TYPE_NOTE) "Nota: $title" else "Recordatorio: $title",
                    body = summary.ifBlank { body }
                )
                Toast.makeText(this, "Notificación enviada a las gafas Myvu", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            LogBus.error("NoteDetailActivity: Failed to send to glasses", e)
            Toast.makeText(this, e.userMessage("NoteDetailActivity"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareContent() {
        val title = if (itemType == TYPE_NOTE) currentNote?.title.orEmpty() else currentReminder?.title.orEmpty()
        val body = if (itemType == TYPE_NOTE) currentNote?.body.orEmpty() else currentReminder?.body.orEmpty()
        val summary = if (itemType == TYPE_NOTE) currentNote?.summary.orEmpty() else currentReminder?.summary.orEmpty()
        val shareText = buildString {
            appendLine(title)
            appendLine("-------------------")
            appendLine(body)
            if (summary.isNotBlank()) {
                appendLine()
                appendLine("Resumen IA:")
                appendLine(summary)
            }
        }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, shareText)
        }, "Compartir con..."))
    }

    companion object {
        const val EXTRA_ITEM_TYPE = "EXTRA_ITEM_TYPE"
        const val EXTRA_ITEM_ID = "EXTRA_ITEM_ID"
        const val EXTRA_AUTO_PROCESS = "EXTRA_AUTO_PROCESS"

        const val TYPE_NOTE = "TYPE_NOTE"
        const val TYPE_REMINDER = "TYPE_REMINDER"
    }
}

@Composable
private fun NoteDetailScreen(
    isNote: Boolean,
    title: String,
    dateLabel: String,
    tags: String,
    body: String,
    summary: String,
    actionItemsJson: String,
    mindmapData: String,
    attachments: List<Attachment>,
    selectedTab: Int,
    processingStage: String?,
    qaMessages: List<DetailQaMessage>,
    qaQuestion: String,
    qaSending: Boolean,
    onBack: () -> Unit,
    onTabSelect: (Int) -> Unit,
    onEditTitle: () -> Unit,
    onEditBody: () -> Unit,
    onEditTags: () -> Unit,
    onAnalyzeAi: () -> Unit,
    onSendToGlasses: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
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
                title = if (isNote) "Nota" else "Recordatorio",
                subtitle = dateLabel,
                onBack = onBack,
                actions = {
                    IconButton(onClick = onAnalyzeAi) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Analizar con IA")
                    }
                    IconButton(onClick = onSendToGlasses) {
                        Icon(painterResource(R.drawable.ic_glasses), contentDescription = "Enviar a gafas")
                    }
                    IconButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, contentDescription = "Compartir")
                    }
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
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onEditTitle) { Icon(Icons.Filled.Edit, contentDescription = "Editar título") }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(
                        label = tags.ifBlank { "Sin tags" },
                        dotColor = MaterialTheme.colorScheme.primary
                    )
                    TextButton(onClick = onEditTags) { Text("Editar tags") }
                }

                processingStage?.let { ProgressBanner(it) }
            }

            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 12.dp) {
                listOf("Contenido", "Resumen", "Tareas", "Mapa mental", "Preguntar IA").forEachIndexed { idx, label ->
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
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(body.ifBlank { "Sin contenido." }, style = MaterialTheme.typography.bodyLarge)
                                OutlinedButton(onClick = onEditBody) { Text("Editar contenido") }
                            }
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
                                text = summary.ifBlank { "Resumen no generado. Toca el botón de analizar para generarlo con IA." },
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                    2 -> {
                        TaskChecklistSection(
                            actionItemsJson = actionItemsJson,
                            defaultCategory = if (isNote) "Notas" else "Recordatorios",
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

@Composable
private fun SingleFieldEditDialog(
    dialogTitle: String,
    initialValue: String,
    label: String,
    minLines: Int,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(label) },
                minLines = minLines,
                singleLine = minLines == 1,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text.trim()) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}
