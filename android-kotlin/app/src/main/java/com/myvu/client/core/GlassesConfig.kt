package com.myvu.client.core

import android.content.Context
import com.myvu.client.service.BluetoothDeviceManager

/**
 * Single source of truth for glasses display & audio settings (Brightness, Volume, Standby FOV Position).
 * Unifies configuration across Controls dashboard (ConnectActivity), Settings (SettingsActivity), and BLE/RFCOMM session setup.
 */
object GlassesConfig {

    /** Default levels */
    const val DEFAULT_BRIGHTNESS = 3  // Range: 1 to 5
    const val DEFAULT_VOLUME = 11     // Range: 0 to 15
    const val DEFAULT_STANDBY_POS = 0 // Range: 0 to 3

    @JvmStatic
    fun getBrightness(context: Context): Int {
        return Prefs.brightness(context)
    }

    @JvmStatic
    fun setBrightness(context: Context, brightness: Int) {
        val clamped = brightness.coerceIn(1, 5)
        Prefs.setBrightness(context, clamped)
        withConnection { it.setBrightness(clamped) }
        runCatching { BluetoothDeviceManager.getInstance(context).syncGlassesBrightnessAsync(clamped) }
            .onFailure { LogBus.trace("GlassesConfig: skip DB brightness sync: ${it.message}") }
    }

    @JvmStatic
    fun getVolume(context: Context): Int {
        return Prefs.volume(context)
    }

    @JvmStatic
    fun setVolume(context: Context, volume: Int) {
        val clamped = volume.coerceIn(0, 15)
        Prefs.setVolume(context, clamped)
        withConnection { it.setVolume(clamped) }
    }

    @JvmStatic
    fun getStandbyPosition(context: Context): Int {
        return Prefs.standbyPosition(context)
    }

    @JvmStatic
    fun setStandbyPosition(context: Context, position: Int) {
        val clamped = position.coerceIn(0, 3)
        Prefs.setStandbyPosition(context, clamped)
        withConnection { it.setStandbyPosition(clamped) }
    }

    @JvmStatic
    fun getScreenOffTime(context: Context): Int {
        return Prefs.screenOffTime(context)
    }

    @JvmStatic
    fun setScreenOffTime(context: Context, seconds: Int) {
        val clamped = seconds.coerceIn(3, 60)
        Prefs.setScreenOffTime(context, clamped)
        withConnection { it.setScreenOffTime(clamped) }
    }

    @JvmStatic
    fun getNotificationDuration(context: Context): Int {
        return Prefs.notificationDuration(context)
    }

    @JvmStatic
    fun setNotificationDuration(context: Context, seconds: Int) {
        val clamped = seconds.coerceIn(1, 30)
        Prefs.setNotificationDuration(context, clamped)
    }

    private fun withConnection(block: (com.myvu.client.service.ConnectionManager) -> Unit) {
        // Sin conexión activa no hay nada que enviar: el valor ya quedó en Prefs y se aplica al conectar.
        val conn = com.myvu.client.service.MyvuService.activeConnection() ?: return
        try {
            block(conn)
        } catch (e: Exception) {
            LogBus.warn("GlassesConfig: no se pudo aplicar ajuste: ${e.message}")
        }
    }
}
