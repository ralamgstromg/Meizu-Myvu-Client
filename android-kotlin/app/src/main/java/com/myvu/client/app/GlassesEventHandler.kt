package com.myvu.client.app

import android.content.Context
import android.view.KeyEvent
import com.myvu.client.ai.AiResponseMode
import com.myvu.client.ai.DailyBriefingService
import com.myvu.client.ai.HudAnswerPager
import com.myvu.client.ai.HudSummary
import com.myvu.client.ai.SensitiveActionGate
import com.myvu.client.app.feature.GestureAction
import com.myvu.client.app.feature.GlassGesture
import com.myvu.client.app.feature.Notifications
import com.myvu.client.app.feature.SystemSettings
import com.myvu.client.app.feature.Teleprompter
import com.myvu.client.app.feature.TouchGestureManager
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.core.TextToSpeechHelper
import com.myvu.client.core.errors.attempt
import com.myvu.client.service.MirrorNotificationListener
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Handles incoming events registered with InboundRouter (AI triggers, touch gestures,
 * weather requests, and battery updates).
 */
class GlassesEventHandler(
    context: Context?,
    private val inbound: InboundRouter,
    private val delegate: Delegate,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    /** Runs actions confirmed from the temple (they may send messages or call). */
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    interface Delegate {
        fun wakeRelay()
        fun triggerAi(triggerCode: Int)
        fun pageClosed()
        fun refreshWeather()
        fun updateBattery(battery: Int, isCharging: Boolean)
        fun sendAction(actionJson: String)
    }

    private val context: Context? = context?.applicationContext

    init {
        installListeners()
    }

    private fun installListeners() {
        // The glasses' AI button (code:3) and wake word (code:7) both land here.
        inbound.setAiTriggerListener { code: Int, payload: JSONObject? ->
            // control:0 is the button RELEASE / page close. It must NOT
            // abort a turn already in flight -- the release arrives moments
            // after the press -- so it only marks the conversation to end
            // at the next turn boundary.
            if (payload != null && payload.optInt("control", 1) == 0) {
                delegate.pageClosed()
                return@setAiTriggerListener
            }

            val ctx = this@GlassesEventHandler.context
            if (code == 3) {
                val elapsedSinceKey = System.currentTimeMillis() - TouchGestureManager.lastPhysicalKeyEventTime
                if (TouchGestureManager.lastPhysicalKeyEventTime > 0L && elapsedSinceKey in 0..500L) {
                    LogBus.log("Suppressing duplicate AI trigger (code: 3) within ${elapsedSinceKey}ms of physical button key event")
                    return@setAiTriggerListener
                }
                TouchGestureManager.notifyPhysicalButtonPressed(ctx)
            }

            // The glasses' mic audio only flows over the app relay. With
            // the relay down (its retry budget spent), a press listened to
            // nothing and timed out with "0 packets in" -- so treat the
            // press like the glasses asking for the relay back.
            delegate.wakeRelay()
            val actionBtnMapping = TouchGestureManager.getActionButtonMapping(ctx)
            if (code == 3) {
                when (GestureAction.fromId(actionBtnMapping)) {
                    GestureAction.LAUNCH_GEMINI -> {
                        if (ctx != null) TouchGestureManager.launchGeminiAssistant(ctx, isLive = false)
                        return@setAiTriggerListener
                    }
                    GestureAction.LAUNCH_GEMINI_LIVE -> {
                        if (ctx != null) TouchGestureManager.launchGeminiAssistant(ctx, isLive = true)
                        return@setAiTriggerListener
                    }
                    GestureAction.LAUNCH_PHONE_ASSISTANT -> {
                        if (ctx != null) TouchGestureManager.launchPhoneAssistant(ctx)
                        return@setAiTriggerListener
                    }
                    else -> Unit
                }
            }

            delegate.triggerAi(code)
        }

        inbound.setTouchGestureListener { gestureType, rawCode, _, eventTime ->
            if (com.myvu.client.ai.AiConversation.isConversationActive) {
                LogBus.log("GlassesEventHandler: Suppressed touch gesture ($gestureType, code=$rawCode) because AI conversation is active")
                return@setTouchGestureListener
            }
            TouchGestureManager.handleGesture(this.context, gestureType, rawCode, createActionExecutor(), eventTime)
        }

        inbound.setWeatherRequestListener {
            delegate.refreshWeather()
        }

        inbound.setBatteryUpdateListener { battery, isCharging ->
            delegate.updateBattery(battery, isCharging)
        }
    }

    /** Runs a gesture that did not arrive through [InboundRouter] (e.g. phone key events). */
    fun handleGesture(gesture: GlassGesture, rawCode: Int = gesture.code, eventTime: Long = -1L) {
        TouchGestureManager.handleGesture(context, gesture, rawCode, createActionExecutor(), eventTime)
    }

    private fun runConfirmed(action: suspend () -> String) {
        scope.launch {
            val message = try {
                action()
            } catch (e: Exception) {
                LogBus.error("GlassesEventHandler: confirmed action failed", e)
                "No pude ejecutar la acción confirmada."
            }
            showOnHud(message)
        }
    }

    /** Swipes page through a condensed answer while it is open (see HudAnswerPager). */
    private fun pageAnswer(gesture: GlassGesture): Boolean {
        if (!HudAnswerPager.isOpen()) return false
        return when (gesture) {
            GlassGesture.SWIPE_FORWARD -> {
                showOnHud(HudAnswerPager.next() ?: "Fin de la respuesta")
                true
            }
            GlassGesture.SWIPE_BACKWARD -> {
                HudAnswerPager.previous()?.let(::showOnHud)
                true
            }
            else -> false
        }
    }

    private fun showOnHud(message: String) {
        try {
            delegate.sendAction(Notifications.buildShow("MYVU", message))
        } catch (e: Exception) {
            LogBus.warn("GlassesEventHandler: could not show '$message' on HUD: ${e.message}")
        }
    }

    private fun createActionExecutor(): TouchGestureManager.ActionExecutor {
        return object : TouchGestureManager.ActionExecutor {
            // While the AI waits for confirmation of a sensitive action, a double tap
            // confirms it and a backward swipe discards it.
            override fun interceptGesture(gesture: GlassGesture): Boolean {
                if (!SensitiveActionGate.hasPending()) return pageAnswer(gesture)
                return when (gesture) {
                    GlassGesture.DOUBLE_TAP -> {
                        SensitiveActionGate.confirmPending()?.let(::runConfirmed)
                        true
                    }
                    GlassGesture.SWIPE_BACKWARD -> {
                        if (SensitiveActionGate.cancelPending()) showOnHud(SensitiveActionGate.CANCELLED_MESSAGE)
                        true
                    }
                    else -> false
                }
            }

            override fun executeAiAssistant(code: Int) {
                delegate.triggerAi(code)
            }

            override fun executeHudDashboard() {
                LogBus.log("HUD Dashboard action: letting glasses display native HUD dashboard")
            }

            override fun executeVoiceAgentAura() {
                delegate.triggerAi(3)
            }

            override fun executeCreateAiNote() {
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.launchAiNoteRecorder(ctx)
                }
                showOnHud("Grabando nota de voz con IA...")
            }

            override fun executeDailyBriefing() {
                val ctx = this@GlassesEventHandler.context ?: return
                showOnHud("Generando resumen del día...")
                scope.launch {
                    val spoken = DailyBriefingService.generateBriefingText(ctx)
                    val hud = DailyBriefingService.generateHudBriefing(ctx)
                    showOnHud(hud)
                    if (AiResponseMode.fromId(Prefs.aiResponseMode(ctx)) != AiResponseMode.VISUAL_ONLY) {
                        TextToSpeechHelper.speak(spoken, context = ctx)
                    }
                }
            }

            override fun executeReadUnreadNotifications() {
                val ctx = this@GlassesEventHandler.context ?: return
                scope.launch {
                    val summary = MirrorNotificationListener.getUnreadSummary(null)
                    showOnHud(HudSummary.condense(summary))
                    TextToSpeechHelper.speak(summary, context = ctx)
                }
            }

            override fun executeGeminiAssistant() {
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.launchGeminiAssistant(ctx, isLive = false)
                }
            }

            override fun executeGeminiLive() {
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.launchGeminiAssistant(ctx, isLive = true)
                }
            }

            override fun executePhoneAssistant() {
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.launchPhoneAssistant(ctx)
                }
                attempt("HUD feedback: card \"Asistente activado\"") { delegate.sendAction(Notifications.buildShow("MYVU", "Asistente activado")) }
            }

            override fun executeLaunchApp(packageName: String) {
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.launchApp(ctx, packageName)
                }
                try {
                    val appName = if (ctx != null) {
                        try {
                            val pm = ctx.packageManager
                            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
                        } catch (e: Exception) {
                            packageName
                        }
                    } else packageName
                    delegate.sendAction(Notifications.buildShow("MYVU", "Abriendo $appName..."))
                } catch (ignored: Exception) {
                }
            }

            override fun executeWeatherSync() {
                delegate.refreshWeather()
                attempt("HUD feedback: card \"Actualizando clima...\"") { delegate.sendAction(Notifications.buildShow("MYVU", "Actualizando clima...")) }
            }

            override fun executeToggleMirror() {
                val ctx = this@GlassesEventHandler.context ?: return
                val enabled = !Prefs.mirrorEnabled(ctx)
                Prefs.setMirrorEnabled(ctx, enabled)
                LogBus.log("Touchpad gesture -> Notification mirroring " + if (enabled) "ON" else "OFF")
                try {
                    delegate.sendAction(
                        Notifications.buildShow(
                            "MYVU",
                            "Espejo notificaciones: " + if (enabled) "Activado" else "Desactivado"
                        )
                    )
                } catch (ignored: Exception) {
                }
            }

            override fun executeMediaPlayPause() {
                LogBus.log("Touchpad gesture -> Media Play/Pause")
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
                attempt("HUD feedback: card \"Música: Play / Pausa\"") { delegate.sendAction(Notifications.buildShow("MYVU", "Música: Play / Pausa")) }
            }

            override fun executeMediaNext() {
                LogBus.log("Touchpad gesture -> Media Next")
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
                }
                attempt("HUD feedback: card \"Música: Siguiente\"") { delegate.sendAction(Notifications.buildShow("MYVU", "Música: Siguiente")) }
            }

            override fun executeMediaPrevious() {
                LogBus.log("Touchpad gesture -> Media Previous")
                val ctx = this@GlassesEventHandler.context
                if (ctx != null) {
                    TouchGestureManager.sendMediaKey(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                }
                attempt("HUD feedback: card \"Música: Anterior\"") { delegate.sendAction(Notifications.buildShow("MYVU", "Música: Anterior")) }
            }

            override fun executeOpenTeleprompter() {
                LogBus.log("Touchpad gesture -> Open Teleprompter")
                attempt("HUD feedback: open teleprompter") { delegate.sendAction(Teleprompter.buildOpen("", "MYVU")) }
            }

            override fun executeZenMode() {
                val ctx = this@GlassesEventHandler.context ?: return
                val enabled = !Prefs.zenModeEnabled(ctx)
                Prefs.setZenModeEnabled(ctx, enabled)
                LogBus.log("Touchpad gesture -> Zen mode " + if (enabled) "ON" else "OFF")
                try {
                    delegate.sendAction(SystemSettings.setZenMode(enabled))
                    delegate.sendAction(
                        Notifications.buildShow(
                            "MYVU",
                            "Modo Zen: " + if (enabled) "Activado" else "Desactivado"
                        )
                    )
                } catch (ignored: Exception) {
                }
            }

            override fun executeNone() {
                LogBus.log("Touchpad gesture -> None")
            }
        }
    }
}
