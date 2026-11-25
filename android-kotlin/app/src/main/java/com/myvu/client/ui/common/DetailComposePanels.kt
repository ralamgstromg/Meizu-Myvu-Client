package com.myvu.client.ui.common

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.myvu.client.core.LogBus
import com.myvu.client.core.MindMapVisualizerHelper
import com.myvu.client.core.errors.userMessage
import com.myvu.client.database.Attachment
import com.myvu.client.database.AttachmentType
import com.myvu.client.database.TodoRepository
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DetailQaMessage(
    val isUser: Boolean,
    val text: String
)

@Composable
fun AttachmentsSection(
    attachments: List<Attachment>,
    onTakePhoto: () -> Unit,
    onPickFile: () -> Unit,
    onRemove: (Attachment) -> Unit,
    onAskAbout: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var inspected by remember { mutableStateOf<Attachment?>(null) }
    var pendingDelete by remember { mutableStateOf<Attachment?>(null) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onTakePhoto, modifier = Modifier.weight(1f)) {
                Text("Cámara", maxLines = 1)
            }
            OutlinedButton(onClick = onPickFile, modifier = Modifier.weight(1f)) {
                Text("Adjuntar archivo", maxLines = 1)
            }
        }

        if (attachments.isNotEmpty()) {
            Text(
                text = "Adjuntos (${attachments.size})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                attachments.forEach { att ->
                    AttachmentCard(
                        att = att,
                        onClick = { inspected = att },
                        onRemoveClick = { pendingDelete = att }
                    )
                }
            }
        }
    }

    inspected?.let { att ->
        val snippet = att.extractedText.ifBlank { "(Sin texto extraído o formato binario)" }
        val sizeKb = att.fileSizeBytes / 1024
        AlertDialog(
            onDismissRequest = { inspected = null },
            title = { Text(att.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Tipo: ${att.fileType.name} • $sizeKb KB",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        if (snippet.length > 900) snippet.take(900) + "..." else snippet,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val fileName = att.fileName
                    inspected = null
                    onAskAbout("Explica o resume el archivo $fileName")
                }) { Text("Preguntar IA") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        pendingDelete = att
                        inspected = null
                    }) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { inspected = null }) { Text("Cerrar") }
                }
            }
        )
    }

    pendingDelete?.let { att ->
        ConfirmDialog(
            title = "Eliminar adjunto",
            text = "¿Deseas eliminar '${att.fileName}'?",
            confirmLabel = "Eliminar",
            destructive = true,
            onConfirm = { onRemove(att); pendingDelete = null },
            onDismiss = { pendingDelete = null }
        )
    }
}

@Composable
private fun AttachmentCard(
    att: Attachment,
    onClick: () -> Unit,
    onRemoveClick: () -> Unit
) {
    val thumbPath = att.thumbnailPath?.takeIf { File(it).exists() }
        ?: att.filePath.takeIf { att.fileType == AttachmentType.IMAGE && File(it).exists() }
    val thumbBitmap by produceState<Bitmap?>(initialValue = null, thumbPath) {
        value = if (thumbPath != null) {
            withContext(Dispatchers.IO) {
                try {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeFile(thumbPath, opts)
                } catch (_: Exception) { null }
            }
        } else null
    }

    Card(
        modifier = Modifier.width(156.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        att.fileType.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onRemoveClick, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = "Eliminar adjunto", modifier = Modifier.size(16.dp))
                }
            }

            if (thumbBitmap != null) {
                Image(
                    bitmap = thumbBitmap!!.asImageBitmap(),
                    contentDescription = att.fileName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(10.dp))
                )
            }

            Text(
                att.fileName,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${att.fileSizeBytes / 1024} KB",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private data class ParsedTask(
    val index: Int,
    val text: String,
    val done: Boolean,
    val priority: String
)

@Composable
fun TaskChecklistSection(
    actionItemsJson: String,
    defaultCategory: String,
    onTasksJsonChanged: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    var showAddDialog by remember { mutableStateOf(false) }

    val tasks = remember(actionItemsJson) {
        if (actionItemsJson.isBlank() || actionItemsJson == "[]") emptyList()
        else try {
            val arr = JSONArray(actionItemsJson)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = obj.optString("text", "").ifBlank { obj.optString("task", "") }
                if (text.isBlank()) return@mapNotNull null
                ParsedTask(
                    index = i,
                    text = text,
                    done = obj.optBoolean("done", false),
                    priority = obj.optString("priority", "MEDIA").uppercase()
                )
            }
        } catch (e: Exception) {
            LogBus.error("TaskChecklistSection: Error parsing tasks JSON", e)
            emptyList()
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showAddDialog = true }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Nueva tarea", maxLines = 1)
            }
            Button(
                enabled = tasks.isNotEmpty(),
                onClick = {
                    try {
                        val repo = TodoRepository(ctx)
                        var count = 0
                        tasks.forEach { t ->
                            repo.createTodo(title = t.text, listName = defaultCategory, tags = t.priority.lowercase())
                            count++
                        }
                        Toast.makeText(ctx, "Se exportaron $count tareas a Mis Tareas", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        LogBus.error("TaskChecklistSection: Export failed", e)
                        Toast.makeText(ctx, "Error al exportar. ${e.userMessage("TaskChecklistSection")}", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Exportar todas", maxLines = 1)
            }
        }

        if (tasks.isEmpty()) {
            EmptyStateCard(
                title = "Sin tareas de acción",
                subtitle = "Añade una tarea manualmente o ejecuta el análisis con IA para detectar compromisos.",
                actionLabel = "Añadir tarea",
                onAction = { showAddDialog = true }
            )
        } else {
            tasks.forEach { t ->
                val badgeColor = when (t.priority) {
                    "ALTA", "HIGH" -> MaterialTheme.colorScheme.error
                    "BAJA", "LOW" -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.primary
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = t.done,
                            onCheckedChange = { checked ->
                                try {
                                    val arr = JSONArray(actionItemsJson)
                                    arr.optJSONObject(t.index)?.put("done", checked)
                                    onTasksJsonChanged(arr.toString())
                                } catch (e: Exception) {
                                    LogBus.error("TaskChecklistSection: Error toggling task", e)
                                }
                            }
                        )
                        Text(
                            text = t.text,
                            style = MaterialTheme.typography.bodyMedium,
                            textDecoration = if (t.done) TextDecoration.LineThrough else TextDecoration.None,
                            modifier = Modifier.weight(1f).alpha(if (t.done) 0.55f else 1f)
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = badgeColor.copy(alpha = 0.14f)
                        ) {
                            Text(
                                t.priority,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = badgeColor,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var newTaskText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Nueva tarea de acción") },
            text = {
                OutlinedTextField(
                    value = newTaskText,
                    onValueChange = { newTaskText = it },
                    label = { Text("Descripción de la tarea") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = newTaskText.trim()
                    if (trimmed.isNotBlank()) {
                        try {
                            val arr = if (actionItemsJson.isNotBlank() && actionItemsJson.startsWith("[")) {
                                JSONArray(actionItemsJson)
                            } else JSONArray()
                            arr.put(JSONObject().apply {
                                put("text", trimmed)
                                put("done", false)
                                put("priority", "MEDIA")
                            })
                            onTasksJsonChanged(arr.toString())
                            Toast.makeText(ctx, "Tarea añadida", Toast.LENGTH_SHORT).show()
                        } catch (e: Exception) {
                            LogBus.error("TaskChecklistSection: Add failed", e)
                        }
                    }
                    showAddDialog = false
                }) { Text("Añadir") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Cancelar") } }
        )
    }
}

@Composable
fun MindMapSection(
    title: String,
    mindmapData: String,
    modifier: Modifier = Modifier
) {
    var graphMode by remember { mutableStateOf(true) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val html = remember(title, mindmapData) {
        val source = mindmapData.ifBlank { "mindmap\n  root(($title))\n    Sin datos\n      Genera con IA" }
        MindMapVisualizerHelper.buildMindMapHtml(title, source)
    }

    DisposableEffect(Unit) {
        onDispose {
            try {
                webViewRef?.apply {
                    stopLoading()
                    clearHistory()
                    removeAllViews()
                    destroy()
                }
            } catch (_: Throwable) {}
            webViewRef = null
        }
    }

    Column(modifier = modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(onClick = { graphMode = !graphMode }) {
                Text(if (graphMode) "Ver como texto" else "Ver mapa gráfico")
            }
        }

        if (graphMode) {
            Box(Modifier.fillMaxWidth().height(420.dp).clip(RoundedCornerShape(14.dp))) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setLayerType(View.LAYER_TYPE_HARDWARE, null)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            setBackgroundColor(0)
                            webViewRef = this
                        }
                    },
                    update = { wv ->
                        wv.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                    }
                )
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Text(
                    text = mindmapData.ifBlank { "Mapa mental no disponible. Toca Analizar para generarlo con IA." },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }
}

@Composable
fun AiQaChatSection(
    messages: List<DetailQaMessage>,
    questionText: String,
    isSending: Boolean,
    onQuestionChange: (String) -> Unit,
    onSend: () -> Unit,
    emptyHint: String = "Pregunta cualquier duda sobre este contenido.",
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (messages.isEmpty()) {
            EmptyStateCard(title = "Preguntar a la IA", subtitle = emptyHint)
        } else {
            messages.forEach { msg ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (msg.isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth(0.88f)
                    ) {
                        Text(
                            text = msg.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (msg.isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }

        if (isSending) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = questionText,
                onValueChange = onQuestionChange,
                placeholder = { Text("Escribe tu pregunta...") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (!isSending) onSend() }),
                modifier = Modifier.weight(1f)
            )
            FilledIconButton(
                enabled = !isSending && questionText.isNotBlank(),
                onClick = onSend
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar")
            }
        }
    }
}
