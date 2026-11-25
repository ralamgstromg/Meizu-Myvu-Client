package com.myvu.client.ui.log

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.core.LogBus
import com.myvu.client.core.LogEntry
import com.myvu.client.core.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ActivityLogUiState(
    val entries: List<LogEntry> = emptyList(),
    val filter: LogFilter = LogFilter(),
    val loggingEnabled: Boolean = true,
    val autoScroll: Boolean = true
) {
    val visible: List<LogEntry> get() = filter.apply(entries)
    val counts: Map<LogPreset, Int> get() = countsByPreset(entries)
}

class ActivityLogViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(
        ActivityLogUiState(entries = LogBus.entries(), loggingEnabled = Prefs.loggingEnabled(app))
    )
    val state: StateFlow<ActivityLogUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            LogBus.entryFlow.collect { entry ->
                // Mismo tope que el buffer de LogBus: la lista nunca crece sin límite.
                _state.update { it.copy(entries = (it.entries + entry).takeLast(MAX_ENTRIES)) }
            }
        }
    }

    fun setPreset(p: LogPreset) = _state.update { it.copy(filter = it.filter.copy(preset = p)) }
    fun setQuery(q: String) = _state.update { it.copy(filter = it.filter.copy(query = q)) }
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
