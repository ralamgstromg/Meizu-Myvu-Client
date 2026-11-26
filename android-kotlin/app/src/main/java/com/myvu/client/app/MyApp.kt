package com.myvu.client.app

import android.app.Application
import com.myvu.client.core.LogBus
import com.myvu.client.skills.SkillRegistry

class MyApp : Application() {
    companion object {
        lateinit var instance: MyApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        LogBus.enablePersistence(java.io.File(filesDir, "logbus-warn.log"))
        logPreviousExitReason()
        com.myvu.client.core.Prefs.applyTheme(this)
        CrashReporter.install(this)
        com.myvu.client.core.TextToSpeechHelper.attach(this)
        com.myvu.client.core.SpeechAudioSession.restoreAfterCrash(this)
        SkillRegistry.initialize(this)
        // HealthService y ContextualHudWorker ya no arrancan en frío sin dispositivos conectados;
        // se activan bajo demanda al conectar gafas/wearables.
        if (com.myvu.client.core.Prefs.autoReconnectEnabled(this)) {
            com.myvu.client.service.ServiceWatchdogReceiver.scheduleWatchdog(this)
            LogBus.log("App started — crash reporter installed, SkillRegistry initialized & watchdog scheduled")
        } else {
            com.myvu.client.hud.ContextualHudWorker.cancel(this)
            LogBus.log("App started — crash reporter installed, SkillRegistry initialized (auto-reconnect disabled)")
        }
    }

    /** Registra por qué murió el proceso anterior (cierre forzado, crash, reinstalación…); API 30+. */
    private fun logPreviousExitReason() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        try {
            val am = getSystemService(android.app.ActivityManager::class.java) ?: return
            val last = am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() ?: return
            LogBus.warn("Proceso anterior terminó: reason=${last.reason} status=${last.status} desc=${last.description}")
        } catch (e: Exception) {
            LogBus.trace("ApplicationExitInfo no disponible: ${e.message}")
        }
    }
}
