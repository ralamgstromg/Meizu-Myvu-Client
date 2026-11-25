package com.myvu.client.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.search.SearchIndex
import com.myvu.client.search.SearchIndex.Kind
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryUiState(
    val kinds: Set<Kind> = HomeRules.DEFAULT_KINDS,
    val query: String = "",
    val hits: List<SearchIndex.Hit> = emptyList()
)

/** "Biblioteca": notas, reuniones, recordatorios y tareas en una lista buscable. */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()
    private var pending: Job? = null

    init { refresh() }

    fun setKinds(kinds: Set<Kind>) { _state.update { it.copy(kinds = kinds) }; refresh() }
    fun setQuery(q: String) { _state.update { it.copy(query = q) }; refresh(debounceMs = 250) }

    /** Se llama también al volver a la pestaña: el contenido pudo cambiar en otra pantalla. */
    fun refresh(debounceMs: Long = 0) {
        pending?.cancel()
        pending = viewModelScope.launch {
            if (debounceMs > 0) delay(debounceMs)
            val s = _state.value
            val ctx = getApplication<Application>()
            val hits = if (s.query.isBlank()) SearchIndex.recent(ctx, s.kinds) else SearchIndex.search(ctx, s.query, s.kinds)
            _state.update { it.copy(hits = hits) }
        }
    }
}
