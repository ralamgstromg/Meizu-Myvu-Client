package com.myvu.client.ui.notifapps

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

class AppRow(val pkg: String, val label: String, val icon: ImageBitmap?)

data class NotificationAppsUiState(
    val loading: Boolean = true,
    val query: String = "",
    val rows: List<AppRow> = emptyList(),
    val allowed: Set<String> = emptySet()
) {
    val visible: List<AppRow> get() = AppListRules.filter(rows, query)
    val summary: String get() = AppListRules.summary(allowed.size)
}

/** Reglas puras de la lista de apps (ordenar, buscar, resumir): fáciles de probar sin Android. */
object AppListRules {
    fun filter(rows: List<AppRow>, query: String): List<AppRow> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return rows
        return rows.filter { it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q) }
    }

    /** Las apps activadas primero; dentro de cada grupo, por nombre según el idioma del dispositivo. */
    fun sort(rows: List<AppRow>, allowed: Set<String>, collator: Collator = Collator.getInstance()): List<AppRow> =
        rows.sortedWith { a, b ->
            val sa = a.pkg in allowed
            val sb = b.pkg in allowed
            if (sa != sb) (if (sa) -1 else 1) else collator.compare(a.label, b.label)
        }

    fun summary(count: Int): String = when (count) {
        0 -> "Ninguna app seleccionada: no se refleja nada en las gafas."
        1 -> "1 app reflejará sus notificaciones en las gafas."
        else -> "$count apps reflejarán sus notificaciones en las gafas."
    }
}

class NotificationAppsViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(NotificationAppsUiState(allowed = Prefs.allowedPackages(app)))
    val state: StateFlow<NotificationAppsUiState> = _state.asStateFlow()

    init { load() }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    /** Cada cambio se guarda al instante, como antes (no hay botón Guardar). */
    fun toggle(pkg: String) {
        val next = _state.value.allowed.toMutableSet().apply { if (!add(pkg)) remove(pkg) }
        Prefs.setAllowedPackages(getApplication(), HashSet(next))
        _state.update { it.copy(allowed = next) }
    }

    private fun load() {
        viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) { queryApps() }
            // Se ordena una sola vez: al activar una app no salta de sitio mientras el usuario toca.
            _state.update { it.copy(loading = false, rows = AppListRules.sort(rows, it.allowed)) }
        }
    }

    private fun queryApps(): List<AppRow> {
        val app = getApplication<Application>()
        val pm = app.packageManager
        val blocked = Prefs.blockedPackages(app)
        val seen = HashSet<String>()
        val out = ArrayList<AppRow>()

        fun add(ai: ApplicationInfo) {
            if (!seen.add(ai.packageName) || ai.packageName in blocked) return
            val icon = try {
                ai.loadIcon(pm).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
            } catch (e: Exception) { null }
            out.add(AppRow(ai.packageName, pm.getApplicationLabel(ai).toString(), icon))
        }

        // 1. Apps con icono de lanzador.
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(launchable, 0).forEach { ri -> ri.activityInfo?.applicationInfo?.let(::add) }

        // 2. Apps instaladas que notifican sin lanzador (se omiten las del sistema sin actualizar).
        val installed = try { pm.getInstalledApplications(PackageManager.GET_META_DATA) } catch (e: Exception) { emptyList() }
        for (ai in installed) {
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isSystem && !isUpdatedSystem) continue
            add(ai)
        }
        return out
    }

    private companion object { const val ICON_PX = 96 }
}
