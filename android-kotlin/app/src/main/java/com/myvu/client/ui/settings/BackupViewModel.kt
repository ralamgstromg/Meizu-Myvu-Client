package com.myvu.client.ui.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.core.BackupManager
import com.myvu.client.core.GoogleDriveSyncHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.errors.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class BackupUiState(
    val busy: Boolean = false,
    val status: String? = null,
    val driveConnected: Boolean = false,
    val driveEmail: String? = null,
    val cloudInfo: String = ""
)

/** Resultados que la pantalla muestra en un diálogo (el ViewModel no abre diálogos). */
sealed interface BackupEvent {
    data class BackupCreated(val file: File, val cloudUploaded: Boolean, val driveConnected: Boolean) : BackupEvent
    data class Restored(val result: BackupManager.RestoreResult) : BackupEvent
    data class Failed(val message: String) : BackupEvent
}

/** Respaldo local, copia en Google Drive y restauración. La lógica de negocio sigue en BackupManager y GoogleDriveSyncHelper. */
class BackupViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(BackupUiState())
    val state: StateFlow<BackupUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<BackupEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<BackupEvent> = _events.asSharedFlow()

    private val ctx get() = getApplication<Application>()

    private fun progress(text: String) = _state.update { it.copy(status = text) }

    fun refreshDrive() {
        val connected = GoogleDriveSyncHelper.isConnected(ctx)
        val email = GoogleDriveSyncHelper.getSignedInEmail(ctx)
        _state.update {
            it.copy(
                driveConnected = connected && !email.isNullOrBlank(), driveEmail = email,
                cloudInfo = if (connected) it.cloudInfo else "Sin respaldo en la nube"
            )
        }
        if (!connected || email.isNullOrBlank()) return
        viewModelScope.launch {
            val info = GoogleDriveSyncHelper.checkCloudBackupInfo(ctx)
            _state.update {
                it.copy(
                    cloudInfo = if (info.exists) "En la nube (/myvu/backup/data.zip): ${info.sizeBytes / 1024} KB"
                    else "Google Drive conectado. Sin respaldo en /myvu/backup/"
                )
            }
        }
    }

    fun disconnectDrive() {
        GoogleDriveSyncHelper.disconnect(ctx)
        refreshDrive()
    }

    fun saveCredentials(email: String, token: String, clientId: String, clientSecret: String): String {
        if (clientId.isNotBlank()) GoogleDriveSyncHelper.saveClientCredentials(ctx, clientId, clientSecret)
        val message = when {
            token.isNotBlank() -> { GoogleDriveSyncHelper.saveCustomToken(ctx, token, email.ifBlank { "usuario@google.com" }); "Token de Google Drive guardado" }
            clientId.isNotBlank() -> "Client ID guardado. Ahora puedes iniciar sesión web."
            else -> "Nada que guardar"
        }
        refreshDrive()
        return message
    }

    fun createBackup() = runBusy("Iniciando respaldo de datos…") {
        val file = BackupManager.createBackup(ctx) { progress(it) }
        val connected = GoogleDriveSyncHelper.isConnected(ctx)
        var uploaded = false
        if (connected) {
            progress("Subiendo a Google Drive (/myvu/backup/data.zip)…")
            uploaded = GoogleDriveSyncHelper.uploadBackupToDrive(ctx, file) { progress(it) }
        }
        _events.tryEmit(BackupEvent.BackupCreated(file, uploaded, connected))
        refreshDrive()
    }

    fun restoreFromDrive() = runBusy("Descargando respaldo desde Google Drive…") {
        val zip = GoogleDriveSyncHelper.downloadBackupFromDrive(ctx) { progress(it) }
        if (zip == null || !zip.exists()) {
            _events.tryEmit(BackupEvent.Failed("No se pudo descargar el archivo desde Google Drive."))
            return@runBusy
        }
        progress("Procesando y restaurando datos…")
        val result = withContext(Dispatchers.IO) { zip.inputStream().use { BackupManager.restoreBackup(ctx, it) { s -> progress(s) } } }
        zip.delete()
        emitRestore(result)
    }

    fun restoreFromUri(uri: Uri) = runBusy("Restaurando archivo local…") {
        val result = withContext(Dispatchers.IO) {
            ctx.contentResolver.openInputStream(uri)?.use { BackupManager.restoreBackup(ctx, it) { s -> progress(s) } }
                ?: BackupManager.RestoreResult(false, "No se pudo abrir el archivo seleccionado.")
        }
        emitRestore(result)
    }

    private fun emitRestore(result: BackupManager.RestoreResult) {
        _events.tryEmit(if (result.success) BackupEvent.Restored(result) else BackupEvent.Failed(result.message))
    }

    /** Ejecuta una operación larga con bloqueo de botones y mensaje de error entendible si falla. */
    private fun runBusy(first: String, block: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, status = first) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                LogBus.error("Backup operation failed", e)
                val msg = e.userMessage("BackupViewModel")
                progress("Error. $msg")
                _events.tryEmit(BackupEvent.Failed(msg))
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
