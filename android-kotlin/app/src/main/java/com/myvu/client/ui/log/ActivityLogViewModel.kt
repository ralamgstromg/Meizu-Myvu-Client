package com.myvu.client.ui.log

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.app.CrashReporter
import com.myvu.client.core.LogBus
import com.myvu.client.core.LogEntry
import com.myvu.client.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ActivityLogUiState(
    val entries: List<LogEntry> = emptyList(),
    val filter: LogFilter = LogFilter(),
    val loggingEnabled: Boolean = true,
    val autoScroll: Boolean = true,
    val crashCount: Int = 0,
    val latestCrashName: String = "",
    val latestCrashText: String = ""
) {
    val visible: List<LogEntry> get() = filter.apply(entries)
    val counts: Map<LogPreset, Int> get() = countsByPreset(entries)
    val sourceCounts: Map<LogSourceFilter, Int> get() = countsBySource(entries)
    val levelCounts: Map<LogLevelFilter, Int> get() = countsByLevel(entries)
}

class ActivityLogViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        ActivityLogUiState(entries = LogBus.entries(), loggingEnabled = Prefs.loggingEnabled(app))
    )
    val state: StateFlow<ActivityLogUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            LogBus.entryFlow.collect { entry ->
                _state.update { it.copy(entries = (it.entries + entry).takeLast(MAX_ENTRIES)) }
            }
        }
        refreshCrashReports()
    }

    fun refreshCrashReports() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val (count, name, text) = withContext(Dispatchers.IO) {
                val files = CrashReporter.logFiles(app)
                val first = files.firstOrNull()
                Triple(files.size, first?.name.orEmpty(), first?.let { runCatching { it.readText().takeLast(24_000) }.getOrNull() }.orEmpty())
            }
            _state.update { it.copy(crashCount = count, latestCrashName = name, latestCrashText = text) }
        }
    }

    fun setPreset(p: LogPreset) = _state.update { it.copy(filter = it.filter.copy(preset = p)) }
    fun setSourceFilter(s: LogSourceFilter) = _state.update { it.copy(filter = it.filter.copy(sourceFilter = s)) }
    fun setLevelFilter(l: LogLevelFilter) = _state.update { it.copy(filter = it.filter.copy(levelFilter = l)) }
    fun setQuery(q: String) = _state.update { it.copy(filter = it.filter.copy(query = q)) }
    fun resetFilters() = _state.update { it.copy(filter = LogFilter()) }
    fun setAutoScroll(on: Boolean) = _state.update { it.copy(autoScroll = on) }

    fun setLogging(on: Boolean) {
        Prefs.setLoggingEnabled(getApplication(), on)
        _state.update { it.copy(loggingEnabled = on, entries = if (on) it.entries else emptyList()) }
    }

    fun clear() {
        LogBus.clear()
        _state.update { it.copy(entries = emptyList()) }
    }

    private companion object { const val MAX_ENTRIES = 2000 }
}
