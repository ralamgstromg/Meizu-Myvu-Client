package com.myvu.client.ui

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.myvu.client.ai.ActionPolicy
import com.myvu.client.ai.AiProvider
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.ai.Persona
import com.myvu.client.core.Prefs
import com.myvu.client.core.errors.userMessage
import com.myvu.client.hud.ContextualHudWorker
import com.myvu.client.ui.components.ChoiceRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection
import com.myvu.client.ui.components.SwitchRow
import com.myvu.client.ui.theme.MyvuTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Todo lo del asistente de IA en una pantalla: quién responde, cómo habla y qué puede hacer solo. */
class AiSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MyvuTheme { AiSettingsScreen(onBack = { finish() }) } }
    }
}

private val RESPONSE_MODES = listOf(AiResponseMode.VOICE_AND_VISUAL, AiResponseMode.VOICE_ONLY, AiResponseMode.VISUAL_ONLY)

private data class LocaleOption(val localeTag: String, val currencyCode: String, val label: String)

private val LOCALE_OPTIONS = listOf(
    LocaleOption("es-CO", "COP", "Colombia (es-CO · COP)"),
    LocaleOption("es-MX", "MXN", "México (es-MX · MXN)"),
    LocaleOption("es-ES", "EUR", "España (es-ES · EUR)"),
    LocaleOption("es-AR", "ARS", "Argentina (es-AR · ARS)"),
    LocaleOption("en-US", "USD", "Estados Unidos (en-US · USD)")
)

private fun AiResponseMode.label() = when (this) {
    AiResponseMode.VOICE_AND_VISUAL -> "Voz y pantalla"
    AiResponseMode.VOICE_ONLY -> "Solo voz"
    AiResponseMode.VISUAL_ONLY -> "Solo pantalla de las gafas"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AiSettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var provider by remember { mutableStateOf(AiProvider.fromId(Prefs.aiProvider(ctx))) }
    var persona by remember { mutableStateOf(Persona.fromId(Prefs.persona(ctx))) }
    var mode by remember { mutableStateOf(AiResponseMode.fromId(Prefs.aiResponseMode(ctx))) }
    var localeOption by remember {
        val currentTag = Prefs.userLocaleTag(ctx)
        mutableStateOf(LOCALE_OPTIONS.find { it.localeTag.equals(currentTag, ignoreCase = true) } ?: LOCALE_OPTIONS.first())
    }
    var proactive by remember { mutableStateOf(Prefs.proactiveHudEnabled(ctx)) }
    var confirmActions by remember { mutableStateOf(Prefs.actionPolicy(ctx) != ActionPolicy.ALLOW_ALL) }
    var askDisableConfirm by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Asistente de IA") }, navigationIcon = { TextButton(onClick = onBack) { Text("‹ Atrás") } }) }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            SettingsSection("Proveedor") {
                ChoiceRow("Servicio", AiProvider.entries, provider, { it.label }) {
                    provider = it
                    Prefs.setAiProvider(ctx, it.id)
                }
                RowDivider()
                ProviderFields(provider, advanced)
            }
            ConnectionTest(provider)

            SettingsSection("Cómo responde") {
                ChoiceRow("Personalidad", Persona.entries, persona, { it.label }, { it.description }) {
                    persona = it
                    Prefs.setPersona(ctx, it.id)
                }
                RowDivider()
                ChoiceRow("Entrega", RESPONSE_MODES, mode, { it.label() }) {
                    mode = it
                    Prefs.setAiResponseMode(ctx, it.id)
                }
                RowDivider()
                ChoiceRow("Región y moneda", LOCALE_OPTIONS, localeOption, { it.label }) {
                    localeOption = it
                    Prefs.setUserLocaleTag(ctx, it.localeTag)
                    Prefs.setUserCurrencyCode(ctx, it.currencyCode)
                }
            }

            SettingsSection("Automático") {
                SwitchRow("Tarjetas proactivas en las gafas", "Avisos breves: recordatorio próximo, batería baja. Máximo uno cada 20 min.", proactive) {
                    proactive = it
                    Prefs.setProactiveHudEnabled(ctx, it)
                    ContextualHudWorker.sync(ctx)
                }
                RowDivider()
                SwitchRow("Confirmar antes de enviar o llamar", "Recomendado: la IA te pregunta antes de actuar en tu nombre.", confirmActions) { on ->
                    if (on) {
                        confirmActions = true
                        Prefs.setActionPolicy(ctx, ActionPolicy.CONFIRM_SENSITIVE)
                    } else {
                        askDisableConfirm = true
                    }
                }
            }

            SettingsSection("Avanzado") {
                SwitchRow("Mostrar opciones avanzadas", "Endpoint y certificados SSL", advanced) { advanced = it }
            }
        }
    }

    if (askDisableConfirm) {
        AlertDialog(
            onDismissRequest = { askDisableConfirm = false },
            title = { Text("Desactivar confirmación") },
            text = { Text("La IA podrá enviar mensajes y hacer llamadas sin preguntarte. Un mensaje o página que lea podría engañarla para actuar en tu nombre. ¿Desactivar de todos modos?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmActions = false
                    Prefs.setActionPolicy(ctx, ActionPolicy.ALLOW_ALL)
                    askDisableConfirm = false
                }) { Text("Desactivar") }
            },
            dismissButton = { TextButton(onClick = { askDisableConfirm = false }) { Text("Cancelar") } }
        )
    }
}

/** Clave, modelo y (avanzado) endpoint/SSL del proveedor activo. Se recomponen al cambiar de proveedor. */
@Composable
private fun ProviderFields(provider: AiProvider, advanced: Boolean) {
    val ctx = LocalContext.current
    var key by remember(provider) { mutableStateOf(Prefs.aiApiKey(ctx, provider.id)) }
    var model by remember(provider) { mutableStateOf(Prefs.aiModel(ctx, provider.id)) }
    var endpoint by remember(provider) { mutableStateOf(Prefs.aiEndpoint(ctx, provider.id)) }
    var ignoreSsl by remember { mutableStateOf(Prefs.ignoreSsl(ctx)) }
    val showEndpoint = provider == AiProvider.LOCAL || advanced

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = key,
            onValueChange = { key = it; Prefs.setAiApiKey(ctx, provider.id, it) },
            label = { Text("Clave de API") },
            supportingText = { if (provider.console.isNotBlank()) Text("Se obtiene en ${provider.console}. Se guarda cifrada en este teléfono.") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = model,
            onValueChange = { model = it; Prefs.setAiModel(ctx, provider.id, it.trim()) },
            label = { Text("Modelo") },
            placeholder = { if (provider.defaultModel.isNotBlank()) Text(provider.defaultModel) },
            supportingText = { if (provider.defaultModel.isNotBlank()) Text("Vacío = ${provider.defaultModel}") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (provider.suggestedModels.isNotEmpty()) {
            val activeModel = model.ifBlank { provider.defaultModel }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                provider.suggestedModels.forEach { candidate ->
                    FilterChip(
                        selected = activeModel == candidate,
                        onClick = {
                            model = candidate
                            Prefs.setAiModel(ctx, provider.id, candidate)
                        },
                        label = { Text(candidate) }
                    )
                }
            }
        }
        if (showEndpoint) {
            OutlinedTextField(
                value = endpoint,
                onValueChange = { endpoint = it; Prefs.setAiEndpoint(ctx, provider.id, it.trim()) },
                label = { Text("Endpoint (URL)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
    if (advanced) {
        RowDivider()
        SwitchRow("Permitir certificados autofirmados", "Solo para servidores locales de confianza", ignoreSsl) {
            ignoreSsl = it
            Prefs.setIgnoreSsl(ctx, it)
        }
    }
}

/** Botón "Probar conexión": una petición mínima con los valores guardados y un resultado entendible. */
@Composable
private fun ConnectionTest(provider: AiProvider) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember(provider) { mutableStateOf<String?>(null) }

    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(enabled = !running, onClick = {
            running = true
            result = null
            scope.launch {
                result = withContext(Dispatchers.IO) {
                    try {
                        val client = provider.newClient(
                            ctx, Prefs.aiApiKey(ctx, provider.id), Prefs.aiModel(ctx, provider.id),
                            Prefs.aiEndpoint(ctx, provider.id), "Responde solo: OK"
                        )
                        if (!client.isConfigured()) "Falta la clave de API (o el endpoint)." else {
                            client.ask("Hola"); "Conexión correcta ✓"
                        }
                    } catch (e: Exception) {
                        e.userMessage("AiSettings.test")
                    }
                }
                running = false
            }
        }) { Text("Probar conexión") }
        if (running) CircularProgressIndicator(Modifier.padding(4.dp))
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f)) }
    }
}
