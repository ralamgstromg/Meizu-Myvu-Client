package com.myvu.client.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.ApiException
import com.myvu.client.core.BackupManager
import com.myvu.client.core.GoogleDriveSyncHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.errors.userMessage
import com.myvu.client.ui.GoogleOAuthActivity
import com.myvu.client.ui.components.ActionRow
import com.myvu.client.ui.components.ConfirmDialog
import com.myvu.client.ui.components.InfoRow
import com.myvu.client.ui.components.RowDivider
import com.myvu.client.ui.components.SettingsSection

/** Diálogos de la cadena de respaldo/restauración; solo uno visible a la vez. */
private sealed interface BackupDialog {
    data object None : BackupDialog
    data object ConnectMenu : BackupDialog
    data object Unlink : BackupDialog
    data object NeedClientId : BackupDialog
    data object Credentials : BackupDialog
    data object Sha1 : BackupDialog
    data object RestoreMenu : BackupDialog
    data object RestoreFromDriveConfirm : BackupDialog
    data class RestoreFromFileConfirm(val uri: Uri) : BackupDialog
    data class Created(val message: String) : BackupDialog
    data class Restored(val result: BackupManager.RestoreResult) : BackupDialog
}

private val ZIP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "*/*")

@Composable
fun BackupPage(vm: BackupViewModel, onRestart: () -> Unit) {
    val ctx = LocalContext.current
    val s by vm.state.collectAsState()
    var dialog by remember { mutableStateOf<BackupDialog>(BackupDialog.None) }
    fun toast(t: String, long: Boolean = false) = Toast.makeText(ctx, t, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()

    val webAuth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) { vm.refreshDrive(); toast("¡Google Drive vinculado!") }
    }
    val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(r.data).getResult(ApiException::class.java)
            if (account != null) { toast("Conectado a Google Drive: ${account.email}"); vm.refreshDrive() }
        } catch (e: Exception) {
            LogBus.error("Google Sign-In failed", e)
            toast("Error de Play Services. ${e.userMessage("BackupPage")}\nUsa la conexión web o un token.", long = true)
            vm.refreshDrive()
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) dialog = BackupDialog.RestoreFromFileConfirm(uri)
    }

    LaunchedEffect(Unit) { vm.refreshDrive() }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            dialog = when (e) {
                is BackupEvent.BackupCreated -> BackupDialog.Created(
                    "¡Respaldo creado!\n\n📁 ${e.file.name} (${e.file.length() / 1024} KB)\n💾 /Download/MYVU/${e.file.name}\n" +
                        "🔒 Las claves de IA y los tokens no se incluyen.\n" +
                        when {
                            e.cloudUploaded -> "☁️ Subido a Google Drive: /myvu/backup/data.zip"
                            !e.driveConnected -> "💡 Google Drive no vinculado (solo local)"
                            else -> "⚠️ No se pudo sincronizar en la nube"
                        }
                )
                is BackupEvent.Restored -> BackupDialog.Restored(e.result)
                is BackupEvent.Failed -> { toast(e.message, long = true); BackupDialog.None }
            }
        }
    }

    SettingsSection("Google Drive") {
        InfoRow("Cuenta", if (s.driveConnected) s.driveEmail.orEmpty() else "No vinculada")
        RowDivider()
        InfoRow("Respaldo en la nube", s.cloudInfo.ifEmpty { "—" })
        RowDivider()
        ActionRow(if (s.driveConnected) "Desvincular cuenta" else "Vincular Google Drive") {
            dialog = if (s.driveConnected) BackupDialog.Unlink else BackupDialog.ConnectMenu
        }
    }

    SettingsSection("Respaldo") {
        ActionRow("Crear copia de seguridad", "Notas, recordatorios, tareas, grabaciones y ajustes") { if (!s.busy) vm.createBackup() }
        RowDivider()
        ActionRow("Restaurar copia de seguridad") { if (!s.busy) dialog = BackupDialog.RestoreMenu }
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        s.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
    }

    when (val d = dialog) {
        BackupDialog.None -> Unit
        BackupDialog.Unlink -> ConfirmDialog(
            "Google Drive", "¿Desvincular la cuenta ${s.driveEmail ?: "actual"} de la aplicación?", "Desvincular",
            onConfirm = { vm.disconnectDrive(); toast("Cuenta desvinculada"); dialog = BackupDialog.None }, onDismiss = { dialog = BackupDialog.None }
        )
        BackupDialog.ConnectMenu -> ChoiceDialog(
            "Vincular Google Drive",
            listOf("🔑 Configurar Client ID / token (recomendado)", "🌐 Iniciar sesión web", "📱 Conexión nativa (Play Services)", "📋 Ver SHA-1 y paquete (Google Cloud)"),
            onPick = { i ->
                dialog = BackupDialog.None
                when (i) {
                    0 -> dialog = BackupDialog.Credentials
                    1 -> if (GoogleDriveSyncHelper.hasValidClientId(ctx)) webAuth.launch(Intent(ctx, GoogleOAuthActivity::class.java)) else dialog = BackupDialog.NeedClientId
                    2 -> signIn.launch(GoogleSignIn.getClient(ctx, GoogleDriveSyncHelper.getGoogleSignInOptions()).signInIntent)
                    3 -> dialog = BackupDialog.Sha1
                }
            },
            onDismiss = { dialog = BackupDialog.None }
        )
        BackupDialog.NeedClientId -> ConfirmDialog(
            "Configuración requerida",
            "Para la conexión web necesitas el Client ID de Google Cloud (tipo Web o Desktop). ¿Configurarlo ahora?", "Configurar",
            onConfirm = { dialog = BackupDialog.Credentials }, onDismiss = { dialog = BackupDialog.None }
        )
        BackupDialog.Credentials -> CredentialsDialog(
            initialEmail = GoogleDriveSyncHelper.getSignedInEmail(ctx).orEmpty(),
            initialClientId = GoogleDriveSyncHelper.getClientId(ctx), initialSecret = GoogleDriveSyncHelper.getClientSecret(ctx),
            onSave = { email, token, id, secret -> toast(vm.saveCredentials(email, token, id, secret), long = true); dialog = BackupDialog.None },
            onDismiss = { dialog = BackupDialog.None }
        )
        BackupDialog.Sha1 -> {
            val sha1 = GoogleDriveSyncHelper.getAppSha1Fingerprint(ctx)
            val info = "📦 Paquete:\n${ctx.packageName}\n\n🔑 SHA-1:\n$sha1\n\n🌐 Redirect URI (OAuth web):\nhttp://localhost/oauth2callback"
            AlertDialog(
                onDismissRequest = { dialog = BackupDialog.None }, title = { Text("Firma del APK") }, text = { Text(info) },
                confirmButton = { TextButton(onClick = { copy(ctx, "MYVU App Info", "Package: ${ctx.packageName}\nSHA-1: $sha1\nRedirect: http://localhost/oauth2callback"); toast("Información copiada") }) { Text("Copiar todo") } },
                dismissButton = { TextButton(onClick = { dialog = BackupDialog.None }) { Text("Cerrar") } }
            )
        }
        BackupDialog.RestoreMenu -> ChoiceDialog(
            "Restaurar copia de seguridad",
            if (s.driveConnected) listOf("☁️ Desde Google Drive", "📁 Seleccionar archivo .zip") else listOf("📁 Seleccionar archivo .zip", "☁️ Vincular Google Drive"),
            onPick = { i ->
                dialog = BackupDialog.None
                val fromDrive = if (s.driveConnected) i == 0 else false
                val pickFile = if (s.driveConnected) i == 1 else i == 0
                when {
                    fromDrive -> dialog = BackupDialog.RestoreFromDriveConfirm
                    pickFile -> filePicker.launch(ZIP_TYPES)
                    else -> dialog = BackupDialog.ConnectMenu
                }
            },
            onDismiss = { dialog = BackupDialog.None }
        )
        BackupDialog.RestoreFromDriveConfirm -> ConfirmDialog(
            "Confirmar restauración",
            "Se descargarán y restaurarán notas, recordatorios, tareas, grabaciones y ajustes desde Google Drive. ¿Sobrescribir los datos actuales?", "Restaurar",
            onConfirm = { dialog = BackupDialog.None; vm.restoreFromDrive() }, onDismiss = { dialog = BackupDialog.None }
        )
        is BackupDialog.RestoreFromFileConfirm -> ConfirmDialog(
            "Confirmar restauración", "Se restaurarán los datos del archivo ZIP seleccionado. ¿Sobrescribir los datos actuales?", "Restaurar",
            onConfirm = { dialog = BackupDialog.None; vm.restoreFromUri(d.uri) }, onDismiss = { dialog = BackupDialog.None }
        )
        is BackupDialog.Created -> AlertDialog(
            onDismissRequest = { dialog = BackupDialog.None }, title = { Text("Copia de seguridad") }, text = { Text(d.message) },
            confirmButton = { TextButton(onClick = { dialog = BackupDialog.None }) { Text("Aceptar") } }
        )
        is BackupDialog.Restored -> AlertDialog(
            onDismissRequest = {}, title = { Text("¡Restauración exitosa!") },
            text = {
                val r = d.result
                Text(
                    "📝 Notas: ${r.notesRestored}\n⏰ Recordatorios: ${r.remindersRestored}\n🎙️ Grabaciones: ${r.recordingsRestored}\n" +
                        "📋 Tareas: ${r.todosRestored}\n🎵 Multimedia: ${r.mediaFilesRestored}\n\n" +
                        "Los ajustes se restauraron. Las claves de IA y la cuenta de Drive no van en el respaldo: vuelve a ingresarlas.\n\n" +
                        "La app debe reiniciarse para cargar los datos."
                )
            },
            confirmButton = { TextButton(onClick = onRestart) { Text("Reiniciar ahora") } }
        )
    }
}

private fun copy(ctx: Context, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText(label, text))
}

@Composable
private fun ChoiceDialog(title: String, options: List<String>, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { Column { options.forEachIndexed { i, o -> TextButton(onClick = { onPick(i) }, modifier = Modifier.fillMaxWidth()) { Text(o) } } } },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}

@Composable
private fun CredentialsDialog(
    initialEmail: String, initialClientId: String, initialSecret: String,
    onSave: (email: String, token: String, clientId: String, secret: String) -> Unit, onDismiss: () -> Unit
) {
    var email by remember { mutableStateOf(initialEmail) }
    var token by remember { mutableStateOf("") }
    var clientId by remember { mutableStateOf(initialClientId) }
    var secret by remember { mutableStateOf(initialSecret) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Credenciales de Google Drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(email, { email = it }, label = { Text("Correo") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text("Token de acceso (opcional)") }, singleLine = true)
                OutlinedTextField(clientId, { clientId = it }, label = { Text("Client ID") }, singleLine = true)
                OutlinedTextField(secret, { secret = it }, label = { Text("Client secret") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(email.trim(), token.trim(), clientId.trim(), secret.trim()) }) { Text("Guardar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } }
    )
}
