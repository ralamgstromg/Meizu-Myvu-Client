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
}
