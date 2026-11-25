package com.myvu.client.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.routines.RoutineAction
import com.myvu.client.routines.RoutineRunner
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TodayUiState(
    val loading: Boolean = true,
    val local: String = "",
    val external: String = "",
    val device: String = HomeRules.deviceSummary(null, null, false)
) {
    val briefing: String get() = "$local $external".trim()
}

/** "Hoy": resumen del día (primero lo local, luego TRM y clima por red) y estado del dispositivo. */
class TodayViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state.asStateFlow()

    init {
        loadBriefing()
        viewModelScope.launch {
            BluetoothDeviceManager.getInstance(app).activeDevice.collect { device ->
                val ready = MyvuService.activeConnection()?.state == ConnectionState.READY
                _state.update { it.copy(device = HomeRules.deviceSummary(device?.name, device?.batteryLevel, ready)) }
            }
        }
    }

    fun loadBriefing() {
        val ctx = getApplication<Application>()
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            val local = async { RoutineRunner.compose(ctx, setOf(RoutineAction.AGENDA, RoutineAction.REMINDERS, RoutineAction.TASKS, RoutineAction.BIRTHDAYS)) }
            val remote = async { RoutineRunner.compose(ctx, setOf(RoutineAction.TRM, RoutineAction.WEATHER)) }
            _state.update { it.copy(local = local.await().replace(". ", ".\n")) }
            _state.update { it.copy(external = remote.await(), loading = false) }
        }
    }

    fun listen() {
        val text = _state.value.briefing
        if (text.isBlank()) return
        val ctx = getApplication<Application>()
        TextToSpeechHelper.init(ctx)
        TextToSpeechHelper.speak(text, context = ctx)
    }
}
