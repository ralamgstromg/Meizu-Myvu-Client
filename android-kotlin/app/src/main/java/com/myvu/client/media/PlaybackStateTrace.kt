package com.myvu.client.media

import android.content.ComponentName
import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.myvu.client.core.LogBus
import com.myvu.client.core.WearState
import com.myvu.client.service.MirrorNotificationListener

/**
 * Diagnóstico de play/pausa espontáneo: registra cada cambio de estado de reproducción de las sesiones de medios
 * activas junto con el estado del sensor de uso de las gafas, para correlacionarlos en el log. Solo lectura.
 */
object PlaybackStateTrace {
    private val callbacks = HashMap<MediaController, MediaController.Callback>()
    private var started = false

    @Synchronized
    fun start(context: Context) {
        if (started) return
        try {
            val app = context.applicationContext
            val mm = app.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            val comp = ComponentName(app, MirrorNotificationListener::class.java)
            mm.addOnActiveSessionsChangedListener({ controllers -> track(controllers.orEmpty()) }, comp)
            track(mm.getActiveSessions(comp))
            registerAudioRouteTrace(app)
            started = true
        } catch (e: SecurityException) {
            LogBus.trace("PlaybackStateTrace -> no notification access: ${e.message}")
        } catch (e: Exception) {
            LogBus.trace("PlaybackStateTrace -> not started: ${e.message}")
        }
    }

    /** Altas/bajas de dispositivos de audio Bluetooth: correlaciona el pausado del reproductor con el enrutado A2DP/HFP. */
    private fun registerAudioRouteTrace(app: Context) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = report("added", added)
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = report("removed", removed)

            private fun report(what: String, devices: Array<out AudioDeviceInfo>) {
                val bt = devices.filter { routeName(it.type) != null }
                if (bt.isEmpty()) return
                LogBus.diag(
                    "Audio route $what: " + bt.joinToString { "${routeName(it.type)}(${it.productName})" } +
                        " mode=${am.mode} ${WearState.describe()}"
                )
            }
        }, null)
    }

    internal fun routeName(type: Int): String? = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "SCO"
        else -> null
    }

    @Synchronized
    private fun track(controllers: List<MediaController>) {
        callbacks.keys.filter { c -> controllers.none { it.sessionToken == c.sessionToken } }.forEach { old ->
            callbacks.remove(old)?.let { runCatching { old.unregisterCallback(it) } }
        }
        for (c in controllers) {
            if (callbacks.keys.any { it.sessionToken == c.sessionToken }) continue
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    LogBus.diag("Playback ${c.packageName} -> ${stateName(state?.state)} ${WearState.describe()}")
                }
            }
            c.registerCallback(cb)
            callbacks[c] = cb
        }
    }

    internal fun stateName(state: Int?): String = when (state) {
        PlaybackState.STATE_PLAYING -> "PLAYING"
        PlaybackState.STATE_PAUSED -> "PAUSED"
        PlaybackState.STATE_STOPPED -> "STOPPED"
        PlaybackState.STATE_BUFFERING -> "BUFFERING"
        null -> "NONE"
        else -> "STATE_$state"
    }
}
