package com.myvu.client.ui.chat

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.myvu.client.R
import com.myvu.client.ai.AgenticToolExecutor
import com.myvu.client.ai.AiProvider
import com.myvu.client.ai.AndroidSpeechRecognizer
import com.myvu.client.ai.DailyBriefingService
import com.myvu.client.ai.PhoneActionExecutor
import com.myvu.client.ai.SensitiveActionGate
import com.myvu.client.ai.VoiceActionRouter
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.core.errors.userMessage
import com.myvu.client.data.ChatMessage
import com.myvu.client.data.UserProfileAnalyzer
import com.myvu.client.database.AppDatabase
import com.myvu.client.database.VoiceRecording
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.skills.SkillExecutor
import com.myvu.client.skills.SkillRegistry
import com.myvu.client.ui.DeviceManagementBottomSheet
import com.myvu.client.ui.NotesActivity
import com.myvu.client.ui.SettingsActivity
import com.myvu.client.ui.VoiceRecorderActivity
import com.myvu.client.ui.components.EmptyStateCard
import com.myvu.client.ui.components.MyvuTopBar
import com.myvu.client.ui.components.StatusPill
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Pantalla principal de Chat con IA en Compose: historial persistente, barras rápidas de skills,
 * adjunto de imágenes, voz STT y acceso directo a dispositivos y ajustes.
 */
class ChatActivity : AppCompatActivity() {

    private var currentSessionId: String = UUID.randomUUID().toString()
    private var speakNextResponse: Boolean = false
    private var inProcessSpeechRecognizer: AndroidSpeechRecognizer? = null

    private var inputText by mutableStateOf("")
    private var attachedImageUri by mutableStateOf<Uri?>(null)
    private var isSending by mutableStateOf(false)
    private var showSkillsDialog by mutableStateOf(false)
    private var showImageSourceDialog by mutableStateOf(false)

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) attachedImageUri = uri
    }

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap != null) {
            saveBitmapToCache(bitmap)?.let { attachedImageUri = it }
        }
    }

    private val sttLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val matches = result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
            val spokenText = matches?.firstOrNull()
            if (!spokenText.isNullOrBlank()) {
                inputText = spokenText
                sendUserQuery(spokenText)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LockScreenHelper.setupShowWhenLocked(this)

        val devManager = BluetoothDeviceManager.getInstance(this)
        devManager.syncPairedDevices()
        val messagesFlow = AppDatabase.getInstance(this).chatDao().getAllMessagesFlow()

        setContent {
            val messages by messagesFlow.collectAsState(initial = emptyList())
            val activeDevice by devManager.activeDevice.collectAsState(initial = null)
            val allDevices by devManager.getAllDevicesFlow().collectAsState(initial = emptyList())
            val connectedCount = allDevices.count { it.isConnected }

            MyvuTheme {
                ChatScreen(
                    messages = messages,
                    inputText = inputText,
                    attachedImageUri = attachedImageUri,
                    isSending = isSending,
                    activeDeviceName = activeDevice?.takeIf { it.isConnected }?.name,
                    connectedCount = connectedCount,
                    showSkillsDialog = showSkillsDialog,
                    showImageSourceDialog = showImageSourceDialog,
                    onBack = { finish() },
                    onOpenDevices = { DeviceManagementBottomSheet.show(supportFragmentManager) },
                    onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                    onInputChange = { inputText = it },
                    onSend = {
                        val trimmed = inputText.trim()
                        if (trimmed.isNotBlank() || attachedImageUri != null) sendUserQuery(trimmed)
                    },
                    onOpenImagePicker = { showImageSourceDialog = true },
                    onDismissImagePicker = { showImageSourceDialog = false },
                    onPickCamera = { showImageSourceDialog = false; cameraLauncher.launch(null) },
                    onPickGallery = { showImageSourceDialog = false; galleryLauncher.launch("image/*") },
                    onClearAttachment = { attachedImageUri = null },
                    onStartVoice = ::launchVoiceStt,
                    onOpenSkillsDialog = { showSkillsDialog = true },
                    onDismissSkillsDialog = { showSkillsDialog = false },
                    onInsertTemplate = { tmpl -> inputText = tmpl },
                    onRunDailyBriefing = ::runDailyBriefing,
                    onOpenNotes = { startActivity(Intent(this, NotesActivity::class.java)) },
                    onOpenReminders = {
                        startActivity(Intent(this, NotesActivity::class.java).putExtra("PAGE", "REMINDERS"))
                    },
                    onStartMeetingRecorder = {
                        startActivity(
                            Intent(this, VoiceRecorderActivity::class.java)
                                .putExtra("CATEGORY", VoiceRecording.CATEGORY_MEETING)
                                .putExtra("AUTO_START_RECORDING", true)
                        )
                    }
                )
            }
        }

        if (intent?.getBooleanExtra(EXTRA_AUTO_START_STT, false) == true) {
            handleAutoStartStt()
        }
        intent?.let { handleInitialQuery(it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_START_STT, false)) {
            handleAutoStartStt()
        }
        handleInitialQuery(intent)
    }

    override fun onResume() {
        super.onResume()
        BluetoothDeviceManager.getInstance(this).refreshAllDeviceBatteries()
    }

    override fun onDestroy() {
        inProcessSpeechRecognizer?.destroy()
        inProcessSpeechRecognizer = null
        super.onDestroy()
    }

    private fun handleInitialQuery(intent: Intent) {
        val query = intent.getStringExtra(EXTRA_INITIAL_QUERY)?.trim().orEmpty()
        intent.removeExtra(EXTRA_INITIAL_QUERY)
        if (query.isNotEmpty()) sendUserQuery(query)
    }

    private fun handleAutoStartStt() {
        speakNextResponse = true
        launchVoiceStt()
    }

    private fun runDailyBriefing() {
        val briefingText = DailyBriefingService.generateBriefingText(this)
        TextToSpeechHelper.speak(briefingText)
        lifecycleScope.launch(Dispatchers.IO) {
            UserProfileAnalyzer.getInstance(this@ChatActivity).recordMessage(
                currentSessionId,
                "AI",
                "Resumen del día:\n\n$briefingText",
                "TEXT",
                "DAILY_BRIEFING"
            )
        }
    }

    private fun saveBitmapToCache(bitmap: Bitmap): Uri? {
        return try {
            val file = File(cacheDir, "chat_attach_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            Uri.fromFile(file)
        } catch (e: Exception) {
            LogBus.error("ChatActivity -> Error saving attached bitmap", e)
            null
        }
    }

    private fun launchVoiceStt() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
            return
        }
        try {
            val langTag = Locale.getDefault().toLanguageTag()
            val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, langTag)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
                putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Habla tu consulta o comando...")
            }
            sttLauncher.launch(intent)
        } catch (e: Exception) {
            LogBus.warn("ChatActivity -> ACTION_RECOGNIZE_SPEECH not available, using in-process AndroidSpeechRecognizer: ${e.message}")
            startInProcessSpeechRecognizer()
        }
    }

    private fun startInProcessSpeechRecognizer() {
        inProcessSpeechRecognizer?.destroy()
        val recognizer = AndroidSpeechRecognizer(this)
        inProcessSpeechRecognizer = recognizer
        Toast.makeText(this, "Escuchando...", Toast.LENGTH_SHORT).show()
        val started = recognizer.start(
            languageTag = Locale.getDefault().toLanguageTag(),
            onPartial = { partial -> inputText = partial },
            onResult = { result ->
                if (result.isNotBlank()) {
                    inputText = result
                    sendUserQuery(result)
                }
            },
            onError = { _, msg -> Toast.makeText(this, "STT: $msg", Toast.LENGTH_SHORT).show() }
        )
        if (!started) {
            Toast.makeText(this, "Reconocimiento de voz no disponible en este dispositivo", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendUserQuery(text: String) {
        val currentImage = attachedImageUri
        val mediaType = if (currentImage != null) "IMAGE" else "TEXT"
        val queryText = if (text.isBlank() && currentImage != null) "[Imagen adjunta]" else text
        val imageUriString = currentImage?.toString()

        inputText = ""
        attachedImageUri = null
        isSending = true

        val analyzer = UserProfileAnalyzer.getInstance(this)
        analyzer.recordMessage(currentSessionId, "USER", queryText, mediaType, imageUriString)

        lifecycleScope.launch(Dispatchers.IO) {
            val executor = PhoneActionExecutor(this@ChatActivity)
            val router = VoiceActionRouter(this@ChatActivity, executor)

            val confirmed = SensitiveActionGate.resolve(queryText)
            val route = if (confirmed == null) router.tryRoute(queryText) else null
            var responseText: String
            var sourceName = "CHAT_UI"

            if (confirmed != null) {
                responseText = try {
                    confirmed()
                } catch (e: Exception) {
                    LogBus.error("ChatActivity -> Confirmed action failed", e)
                    "No pude ejecutar la acción confirmada."
                }
                sourceName = "CONFIRMATION"
            } else if (route != null && route.handled) {
                responseText = route.responseText
                sourceName = route.source.name
            } else {
                val providerId = Prefs.aiProvider(this@ChatActivity)
                val provider = AiProvider.fromId(providerId)
                val apiKey = Prefs.aiApiKey(this@ChatActivity, providerId)
                val model = Prefs.aiModel(this@ChatActivity, providerId)
                val endpoint = Prefs.aiEndpoint(this@ChatActivity, providerId)
                val basePrompt = Prefs.systemPrompt(this@ChatActivity)
                val prompt = basePrompt + SkillRegistry.buildSystemPromptAddendum()
                val client = provider.newClient(this@ChatActivity, apiKey, model, endpoint, prompt)

                if (!client.isConfigured()) {
                    responseText = "El proveedor de IA (${provider.displayName}) no está configurado en Ajustes."
                    sourceName = "ERROR"
                } else {
                    try {
                        val profileContext = analyzer.buildProfilePromptContext()
                        val fullPrompt = profileContext + queryText
                        val rawAnswer = if (client.supportsToolCalling() && imageUriString.isNullOrBlank()) {
                            AgenticToolExecutor(this@ChatActivity, client)
                                .execute(userQuery = fullPrompt, systemPrompt = basePrompt)
                                .finalAnswer
                        } else if (!imageUriString.isNullOrBlank()) {
                            val imageBytes = contentResolver.openInputStream(Uri.parse(imageUriString))?.use { it.readBytes() }
                            if (imageBytes != null && imageBytes.isNotEmpty()) {
                                client.askWithImage(fullPrompt, imageBytes)
                            } else {
                                client.ask(fullPrompt)
                            }
                        } else {
                            client.ask(fullPrompt)
                        }

                        val processed = if (!client.supportsToolCalling()) {
                            val legacyProcessed = executor.processAndExecute(rawAnswer)
                            SkillExecutor.processAndExecute(this@ChatActivity, legacyProcessed)
                        } else {
                            rawAnswer
                        }

                        responseText = if (processed.isNotBlank()) processed else (rawAnswer.ifBlank { "Respuesta vacía de la IA." })
                        sourceName = provider.displayName
                    } catch (e: Exception) {
                        LogBus.error("ChatActivity -> Error querying AI", e)
                        responseText = "Error al consultar la IA. ${e.userMessage("ChatActivity")}"
                        sourceName = "ERROR"
                    }
                }
            }

            analyzer.recordMessage(currentSessionId, "AI", responseText, "TEXT", sourceName)

            if (speakNextResponse) {
                speakNextResponse = false
                TextToSpeechHelper.speak(responseText)
            }

            withContext(Dispatchers.Main) {
                if (!isFinishing && !isDestroyed) {
                    isSending = false
                }
            }
        }
    }

    companion object {
        const val EXTRA_AUTO_START_STT: String = "EXTRA_AUTO_START_STT"
        const val EXTRA_INITIAL_QUERY: String = "EXTRA_INITIAL_QUERY"
    }
}

@Composable
private fun ChatScreen(
    messages: List<ChatMessage>,
    inputText: String,
    attachedImageUri: Uri?,
    isSending: Boolean,
    activeDeviceName: String?,
    connectedCount: Int,
    showSkillsDialog: Boolean,
    showImageSourceDialog: Boolean,
    onBack: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenSettings: () -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onOpenImagePicker: () -> Unit,
    onDismissImagePicker: () -> Unit,
    onPickCamera: () -> Unit,
    onPickGallery: () -> Unit,
    onClearAttachment: () -> Unit,
    onStartVoice: () -> Unit,
    onOpenSkillsDialog: () -> Unit,
    onDismissSkillsDialog: () -> Unit,
    onInsertTemplate: (String) -> Unit,
    onRunDailyBriefing: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenReminders: () -> Unit,
    onStartMeetingRecorder: () -> Unit
) {
    val sem = MyvuTheme.colors
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Scaffold(
        topBar = {
            MyvuTopBar(
                title = "Asistente IA",
                subtitle = activeDeviceName?.let { "Conectado a $it" } ?: "Listo para ayudar",
                onBack = onBack,
                actions = {
                    StatusPill(
                        label = if (connectedCount > 0) "$connectedCount activo(s)" else "Sin gafas",
                        dotColor = if (connectedCount > 0) sem.success else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable(onClick = onOpenDevices).padding(end = 4.dp)
                    )
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Ajustes")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
        ) {
            // Barra compacta de acciones y habilidades rápidas
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(selected = false, onClick = onRunDailyBriefing, label = { Text("Resumen del día") })
                FilterChip(selected = false, onClick = onOpenNotes, label = { Text("Notas") })
                FilterChip(selected = false, onClick = onOpenReminders, label = { Text("Recordatorios") })
                FilterChip(selected = false, onClick = onStartMeetingRecorder, label = { Text("Grabar reunión") })
                FilterChip(selected = false, onClick = onOpenSkillsDialog, label = { Text("Habilidades") })
                FilterChip(selected = false, onClick = { onInsertTemplate("Traduce al español: ") }, label = { Text("Traducir") })
                FilterChip(selected = false, onClick = { onInsertTemplate("Llamar a ") }, label = { Text("Llamar") })
                FilterChip(selected = false, onClick = { onInsertTemplate("Enviar WhatsApp a ") }, label = { Text("WhatsApp") })
                FilterChip(selected = false, onClick = { onInsertTemplate("Clima en ") }, label = { Text("Clima") })
                FilterChip(selected = false, onClick = { onInsertTemplate("Recordar en 30 minutos: ") }, label = { Text("Recordar") })
            }

            if (isSending) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            if (messages.isEmpty()) {
                Column(Modifier.weight(1f).padding(16.dp), verticalArrangement = Arrangement.Center) {
                    EmptyStateCard(
                        title = "Asistente MYVU",
                        subtitle = "Pregunta lo que necesites, adjunta una foto o toca un acceso rápido arriba.",
                        iconRes = R.drawable.ic_sparkle
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(messages, key = { it.id }) { msg ->
                        ChatBubble(msg)
                    }
                    item { Spacer(Modifier.height(4.dp)) }
                }
            }

            // Vista previa de imagen adjunta
            if (attachedImageUri != null) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        UriImagePreview(uriString = attachedImageUri.toString(), modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                        Text("Imagen lista para enviar", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = onClearAttachment) {
                            Icon(Icons.Filled.Close, contentDescription = "Quitar imagen")
                        }
                    }
                }
            }

            // Barra de entrada inferior
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onOpenImagePicker) {
                    Icon(Icons.Filled.Add, contentDescription = "Adjuntar imagen")
                }
                IconButton(onClick = onStartVoice) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = "Dictar por voz", modifier = Modifier.size(22.dp))
                }
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { next ->
                        if (next.contains('\n')) {
                            val clean = next.replace("\n", "").trim()
                            onInputChange(clean)
                            if (clean.isNotBlank() || attachedImageUri != null) onSend()
                        } else {
                            onInputChange(next)
                        }
                    },
                    placeholder = { Text("Escribe o dicta al agente...") },
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.weight(1f)
                )
                FilledIconButton(
                    enabled = !isSending && (inputText.isNotBlank() || attachedImageUri != null),
                    onClick = onSend
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar")
                }
            }
        }
    }

    if (showImageSourceDialog) {
        AlertDialog(
            onDismissRequest = onDismissImagePicker,
            title = { Text("Adjuntar imagen") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onPickCamera, modifier = Modifier.fillMaxWidth()) { Text("Tomar foto con cámara") }
                    TextButton(onClick = onPickGallery, modifier = Modifier.fillMaxWidth()) { Text("Elegir de la galería") }
                }
            },
            confirmButton = { TextButton(onClick = onDismissImagePicker) { Text("Cancelar") } }
        )
    }

    if (showSkillsDialog) {
        val skills = SkillRegistry.getAllSkills()
        AlertDialog(
            onDismissRequest = onDismissSkillsDialog,
            title = { Text("Habilidades disponibles") },
            text = {
                if (skills.isEmpty()) {
                    Text("No hay habilidades registradas.")
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        skills.forEach { sk ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    onDismissSkillsDialog()
                                    onInsertTemplate("Usa la habilidad ${sk.id} para ")
                                },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(sk.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(sk.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismissSkillsDialog) { Text("Cerrar") } }
        )
    }
}

@Composable
private fun ChatBubble(msg: ChatMessage) {
    val isUser = msg.direction == "USER"
    val timeStr = SimpleDateFormat("HH:mm", LocalLocale.current.platformLocale).format(Date(msg.timestamp))
    val sourceLabel = msg.actionResult?.takeUnless {
        it.startsWith("content://") || it.startsWith("file://")
    } ?: if (isUser) "Tú" else "MYVU IA"

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
            tonalElevation = if (isUser) 0.dp else 1.dp,
            modifier = Modifier.widthIn(max = 320.dp)
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!msg.actionResult.isNullOrBlank() &&
                    (msg.actionResult.startsWith("content://") || msg.actionResult.startsWith("file://"))
                ) {
                    UriImagePreview(
                        uriString = msg.actionResult,
                        modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(10.dp))
                    )
                }
                Text(
                    text = msg.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (isUser) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                        else MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = timeStr,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isUser) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun UriImagePreview(uriString: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, uriString) {
        value = withContext(Dispatchers.IO) {
            try {
                ctx.contentResolver.openInputStream(Uri.parse(uriString))?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            } catch (_: Exception) { null }
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = "Imagen adjunta",
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    }
}
