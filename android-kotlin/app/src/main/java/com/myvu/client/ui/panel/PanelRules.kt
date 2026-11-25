package com.myvu.client.ui.panel

import com.myvu.client.service.ConnectionState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Resultado de interpretar el campo MAC del panel. Vacío = búsqueda automática de las gafas. */
sealed interface MacInput {
    data object Auto : MacInput
    data class Valid(val mac: String) : MacInput
    data object Invalid : MacInput
}

/** Fase visible del asistente de emparejamiento, derivada del estado de conexión. */
enum class PairingPhase { SEARCHING, FOUND, ALMOST, SUCCESS, FAILED, IDLE }

object PanelRules {
    private val MAC = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

    fun parseMac(raw: String): MacInput {
        val mac = raw.trim().uppercase()
        return when {
            mac.isEmpty() -> MacInput.Auto
            MAC.matches(mac) -> MacInput.Valid(mac)
            else -> MacInput.Invalid
        }
    }

    fun isBusy(state: ConnectionState): Boolean = state == ConnectionState.BONDING || state == ConnectionState.CONNECTING ||
        state == ConnectionState.PAIRING || state == ConnectionState.SESSION

    fun describe(state: ConnectionState): String = when (state) {
        ConnectionState.BONDING -> "Vinculando…"
        ConnectionState.CONNECTING -> "Conectando…"
        ConnectionState.PAIRING -> "Intercambiando claves…"
        ConnectionState.SESSION -> "Iniciando sesión…"
        ConnectionState.READY -> "Conectado"
        else -> "Desconectado"
    }

    fun phase(state: ConnectionState): PairingPhase = when (state) {
        ConnectionState.CONNECTING, ConnectionState.BONDING -> PairingPhase.SEARCHING
        ConnectionState.PAIRING -> PairingPhase.FOUND
        ConnectionState.SESSION -> PairingPhase.ALMOST
        ConnectionState.READY -> PairingPhase.SUCCESS
        ConnectionState.FAILED -> PairingPhase.FAILED
        else -> PairingPhase.IDLE
    }

    fun batteryLabel(connected: Boolean, level: Int?): String = when {
        !connected -> "--"
        level != null && level in 0..100 -> "$level%"
        else -> "…"
    }

    fun reminderTime(triggerAt: Long, now: Long = System.currentTimeMillis()): String {
        val diffMs = triggerAt - now
        if (diffMs <= 0) return "Ahora"
        val minutes = diffMs / 60_000
        val hours = minutes / 60
        return when {
            minutes < 60 -> "Vence en ${minutes}m"
            hours < 24 -> "Vence en ${hours}h ${minutes % 60}m"
            else -> SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(triggerAt))
        }
    }
}
