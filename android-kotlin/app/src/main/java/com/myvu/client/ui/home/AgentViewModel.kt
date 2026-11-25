package com.myvu.client.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.ai.ActionPolicy
import com.myvu.client.core.Prefs
import com.myvu.client.routines.RoutineRunner
import com.myvu.client.routines.RoutineScheduler
import com.myvu.client.routines.RoutineStore
import com.myvu.client.routines.ScheduledRoutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AgentUiState(
    val routines: List<ScheduledRoutine> = emptyList(),
    val confirmsActions: Boolean = true
)

/** "Agente": acceso al chat y gestión de rutinas programadas. */
class AgentViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(AgentUiState())
    val state: StateFlow<AgentUiState> = _state.asStateFlow()

    init { refresh() }

    fun refresh() {
        val ctx = getApplication<Application>()
        _state.value = AgentUiState(
            routines = RoutineStore.all(ctx).sortedBy { it.hour * 60 + it.minute },
            confirmsActions = Prefs.actionPolicy(ctx) != ActionPolicy.ALLOW_ALL
        )
    }

    fun save(routine: ScheduledRoutine) {
        val ctx = getApplication<Application>()
        RoutineStore.save(ctx, routine)
        RoutineScheduler.schedule(ctx, routine)
        refresh()
    }

    fun delete(routine: ScheduledRoutine) {
        val ctx = getApplication<Application>()
        RoutineScheduler.cancel(ctx, routine)
        RoutineStore.delete(ctx, routine.id)
        refresh()
    }

    fun runNow(routine: ScheduledRoutine) {
        val ctx = getApplication<Application>()
        viewModelScope.launch { RoutineRunner.run(ctx, routine) }
    }
}
