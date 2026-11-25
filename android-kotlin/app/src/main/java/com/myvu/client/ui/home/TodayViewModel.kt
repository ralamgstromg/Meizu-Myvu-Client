package com.myvu.client.ui.home

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.core.errors.AppError
import com.myvu.client.database.ReminderRepository
import com.myvu.client.database.TodoRepository
import com.myvu.client.routines.RoutineAction
import com.myvu.client.routines.RoutineRunner
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.service.ConnectionManager
import com.myvu.client.service.ConnectionState
import com.myvu.client.service.MyvuService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class TodayUiState(
    val loading: Boolean = true,
    val local: String = "",
    val external: String = "",
    val device: String = HomeRules.deviceSummary(null, null, false),
    val deviceConnected: Boolean = false,
    val glassesBattery: Int? = null,
    val lastError: AppError? = null,
    val overdueRemindersCount: Int = 0,
    val nextReminderTitle: String? = null,
    val nextReminderInMin: Long? = null,
    val nextMeetingTitle: String? = null,
    val nextMeetingInMin: Long? = null,
    val pendingTasksCount: Int = 0
) {
    val briefing: String get() = "$local $external".trim()
}

/** "Hoy": resumen del día, insights proactivos (reuniones/vencidos/tareas) y estado del dispositivo. */
class TodayViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(TodayUiState())
    val state: StateFlow<TodayUiState> = _state.asStateFlow()

    private var observedConnection: ConnectionManager? = null
    private var connJob: Job? = null

    init {
        loadBriefing()
        refreshConnectionState()
        refreshProactiveContext()
        viewModelScope.launch {
            BluetoothDeviceManager.getInstance(app).activeDevice.collect { device ->
                val conn = MyvuService.activeConnection()
                val ready = conn?.state == ConnectionState.READY
                _state.update {
                    it.copy(
                        device = HomeRules.deviceSummary(device?.name, device?.batteryLevel, ready),
                        deviceConnected = ready || device?.isConnected == true,
                        glassesBattery = device?.batteryLevel?.takeIf { b -> b in 0..100 },
                        lastError = if (ready) null else conn?.lastErrorFlow?.value
                    )
                }
                refreshConnectionState()
            }
        }
    }

    fun refreshConnectionState() {
        val conn = MyvuService.activeConnection()
        if (conn == null) {
            observedConnection = null
            connJob?.cancel()
            connJob = null
            _state.update { it.copy(lastError = null) }
            return
        }
        if (conn === observedConnection && connJob?.isActive == true) return
        observedConnection = conn
        connJob?.cancel()
        connJob = viewModelScope.launch {
            combine(conn.stateFlow, conn.lastErrorFlow) { s, err -> s to err }.collect { (s, err) ->
                val active = BluetoothDeviceManager.getInstance(getApplication()).activeDevice.value
                val ready = s == ConnectionState.READY
                _state.update {
                    it.copy(
                        device = HomeRules.deviceSummary(active?.name, active?.batteryLevel, ready),
                        deviceConnected = ready || active?.isConnected == true,
                        glassesBattery = (conn.glassesInfo()?.battery ?: active?.batteryLevel)?.takeIf { b -> b in 0..100 },
                        lastError = if (ready) null else err
                    )
                }
            }
        }
    }

    fun refreshProactiveContext() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val reminders = runCatching { ReminderRepository(ctx).getPendingReminders() }.getOrDefault(emptyList())
                val overdue = reminders.count { it.triggerAt in 1 until now }
                val nextRem = reminders.filter { it.triggerAt > now }.minByOrNull { it.triggerAt }
                val pendingTasks = runCatching { TodoRepository(ctx).getPendingTodos().size }.getOrDefault(0)
                val nextMeet = readNextMeeting(ctx, now)
                listOf(overdue, nextRem, pendingTasks, nextMeet)
            }
            val overdue = snapshot[0] as Int
            val nextRem = snapshot[1] as? com.myvu.client.database.Reminder
            val pendingTasks = snapshot[2] as Int
            @Suppress("UNCHECKED_CAST")
            val nextMeet = snapshot[3] as? Pair<String, Long>
            val now = System.currentTimeMillis()
            _state.update {
                it.copy(
                    overdueRemindersCount = overdue,
                    nextReminderTitle = nextRem?.let { r -> r.title.ifBlank { r.body } },
                    nextReminderInMin = nextRem?.let { r -> ((r.triggerAt - now) / 60_000L).coerceAtLeast(0L) },
                    nextMeetingTitle = nextMeet?.first,
                    nextMeetingInMin = nextMeet?.second,
                    pendingTasksCount = pendingTasks
                )
            }
        }
    }

    private fun readNextMeeting(ctx: Application, now: Long): Pair<String, Long>? {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        val limit = now + TimeUnit.HOURS.toMillis(4)
        return try {
            ctx.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART),
                "(${CalendarContract.Events.DTSTART} >= ?) AND (${CalendarContract.Events.DTSTART} <= ?)",
                arrayOf(now.toString(), limit.toString()),
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { c ->
                if (c.moveToFirst()) {
                    val title = c.getString(0)?.trim().takeUnless { it.isNullOrBlank() } ?: "Reunión"
                    val start = c.getLong(1)
                    title to ((start - now) / 60_000L).coerceAtLeast(0L)
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun retryConnection() {
        val ctx = getApplication<Application>()
        MyvuService.activeConnection()?.clearLastError()
        _state.update { it.copy(lastError = null) }
        ContextCompat.startForegroundService(
            ctx,
            Intent(ctx, MyvuService::class.java).setAction(MyvuService.ACTION_RETRY_CONNECTION)
        )
    }

    fun loadBriefing() {
        val ctx = getApplication<Application>()
        _state.update { it.copy(loading = true) }
        refreshProactiveContext()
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
