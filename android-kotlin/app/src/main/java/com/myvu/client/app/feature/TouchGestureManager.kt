package com.myvu.client.app.feature

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.KeyEvent
import com.myvu.client.audio.GeminiAudioRouter
import com.myvu.client.audio.GeminiAudioSessionMode
import com.myvu.client.core.LockScreenHelper
import com.myvu.client.core.LogBus
import com.myvu.client.core.Prefs
import com.myvu.client.service.AutoSendAccessibilityService
import com.myvu.client.service.BluetoothDeviceManager
import com.myvu.client.ui.SendTrampolineActivity
import com.myvu.client.ui.VoiceRecorderActivity
import com.myvu.client.ui.chat.ChatActivity

/**
 * Handles mapping, debounce, multi-tap synthesis, and dispatching of touch gestures and
 * hardware triggers received from the Meizu MYVU glasses to customizable actions.
 */
object TouchGestureManager {
    const val ACTION_NONE: String = "none"
    const val ACTION_GEMINI: String = "launch_gemini"
    const val ACTION_GEMINI_LIVE: String = "gemini_live"
    const val ACTION_PHONE_ASSISTANT: String = "phone_assistant"
    const val ACTION_APP: String = "launch_app"
    const val ACTION_AI_ASSISTANT: String = "ai_assistant"
    const val ACTION_LOCAL_AI: String = "ai_assistant"
    const val ACTION_MEDIA_PLAY_PAUSE: String = "media_play_pause"
    const val ACTION_MEDIA_NEXT: String = "media_next"
    const val ACTION_MEDIA_PREV: String = "media_prev"
    const val ACTION_WEATHER_SYNC: String = "weather_sync"
    const val ACTION_TOGGLE_MIRROR: String = "toggle_mirror"
    const val ACTION_OPEN_TELEPROMPTER: String = "open_teleprompter"
    const val ACTION_ZEN_MODE: String = "zen_mode"
    const val ACTION_HUD_DASHBOARD: String = "hud_dashboard"
    const val ACTION_VOICE_AGENT_AURA: String = "voice_agent_aura"
    const val ACTION_CREATE_AI_NOTE: String = "create_ai_note"
    const val ACTION_DAILY_BRIEFING: String = "daily_briefing"
    const val ACTION_READ_UNREAD_NOTIFICATIONS: String = "read_unread_notifications"

    fun interface ActionExecutor {
        fun executeAiAssistant(code: Int)
        fun executeGeminiAssistant() { executePhoneAssistant() }
        fun executeGeminiLive() { executeGeminiAssistant() }
        fun executePhoneAssistant() { }
        fun executeLaunchApp(packageName: String) { }
        fun executeWeatherSync() { }
        fun executeToggleMirror() { }
        fun executeMediaPlayPause() { }
        fun executeMediaNext() { }
        fun executeMediaPrevious() { }
        fun executeOpenTeleprompter() { }
        fun executeZenMode() { }
        fun executeHudDashboard() { executeNone() }
        fun executeVoiceAgentAura() { executeAiAssistant(3) }
        fun executeCreateAiNote() { }
        fun executeDailyBriefing() { }
        fun executeReadUnreadNotifications() { }
        fun executeNone() { }

        /**
         * Called with the final gesture (after suppression and tap synthesis) before its
         * mapped action. Return true to consume it, e.g. to confirm a pending AI action.
         */
        fun interceptGesture(gesture: GlassGesture): Boolean = false
    }

    internal interface TapScheduler {
        fun schedule(delayMs: Long, task: Runnable)
        fun cancel(task: Runnable)
    }

    /** True when [t] is a valid hardware stamp truncated to whole seconds (no sub-second information). */
    @JvmStatic
    internal fun isWholeSecondStamp(t: Long): Boolean = t > 0L && t % 1000L == 0L

    private const val DEBOUNCE_MS = 200L
    private const val DOUBLE_TAP_MIN_INTERVAL_MS = 30L
    private const val DOUBLE_TAP_MAX_INTERVAL_MS = 1100L
    private const val TRIPLE_TAP_MAX_INTERVAL_MS = 1350L
    internal const val MULTI_TAP_COMMIT_DELAY_MS = 350L
    const val PHYSICAL_BUTTON_SUPPRESSION_MS = 3000L

    @JvmStatic
    var lastPhysicalButtonTime: Long = 0L
        internal set

    @JvmStatic
    var lastPhysicalKeyEventTime: Long = 0L
        internal set

    private var lastTriggerTime = 0L
    private var lastTapTime = 0L
    private var lastTapEventTime = -1L
    private var accumulatedTapCount = 0
    private var pendingTapRunnable: Runnable? = null

    @JvmField
    internal var timeProvider: () -> Long = { System.currentTimeMillis() }

    private val audioHandler by lazy { Handler(Looper.getMainLooper()) }

    private val defaultTapScheduler = object : TapScheduler {
        override fun schedule(delayMs: Long, task: Runnable) {
            audioHandler.postDelayed(task, delayMs)
        }

        override fun cancel(task: Runnable) {
            audioHandler.removeCallbacks(task)
        }
    }

    @JvmField
    internal var tapScheduler: TapScheduler = defaultTapScheduler

    @JvmField
    internal var tapCommitDelayMs: Long = MULTI_TAP_COMMIT_DELAY_MS

    private fun cancelPendingTap() {
        pendingTapRunnable?.let { runCatching { tapScheduler.cancel(it) } }
        pendingTapRunnable = null
    }

    private fun resetTapAccumulator() {
        cancelPendingTap()
        accumulatedTapCount = 0
        lastTapTime = 0L
        lastTapEventTime = -1L
    }

    @JvmStatic
    fun notifyPhysicalButtonPressed(context: Context?) {
        val now = timeProvider()
        lastPhysicalButtonTime = now
        lastTriggerTime = now
        resetTapAccumulator()
        LogBus.log("TouchGestureManager: Physical button press registered. Suppressing temple touch gestures for ${PHYSICAL_BUTTON_SUPPRESSION_MS}ms")
    }

    @JvmStatic
    fun releaseBluetoothSco(context: Context) {
        audioHandler.removeCallbacksAndMessages(null)
        GeminiAudioRouter.stopSession(context, "legacy_release")
    }

    @JvmStatic
    fun resetDebounceForTesting() {
        resetTapAccumulator()
        lastTriggerTime = 0L
        lastPhysicalButtonTime = 0L
        lastPhysicalKeyEventTime = 0L
        timeProvider = { System.currentTimeMillis() }
        tapScheduler = defaultTapScheduler
        tapCommitDelayMs = MULTI_TAP_COMMIT_DELAY_MS
    }

    @JvmStatic
    fun getRawActionIdForGesture(context: Context?, gesture: GlassGesture): String {
        if (context == null) {
            return when (gesture) {
                GlassGesture.TAP -> GestureAction.NONE.id
                GlassGesture.DOUBLE_TAP -> GestureAction.LAUNCH_GEMINI.id
                GlassGesture.TRIPLE_TAP -> GestureAction.LAUNCH_GEMINI.id
                GlassGesture.SWIPE_FORWARD -> GestureAction.MEDIA_NEXT.id
                GlassGesture.SWIPE_BACKWARD -> GestureAction.MEDIA_PREV.id
                GlassGesture.LONG_PRESS -> GestureAction.LAUNCH_LOCAL_AI.id
                GlassGesture.ACTION_BUTTON -> GestureAction.HUD_DASHBOARD.id
                GlassGesture.UNKNOWN -> GestureAction.NONE.id
            }
        }
        val activeGlasses = runCatching {
            BluetoothDeviceManager.getInstance(context).getActiveGlasses()
        }.getOrNull()

        return when (gesture) {
            GlassGesture.TAP -> activeGlasses?.tap1Action?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadTapAction(context)
            GlassGesture.DOUBLE_TAP -> activeGlasses?.tap2Action?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadDoubleTapAction(context)
            GlassGesture.TRIPLE_TAP -> activeGlasses?.tap3Action?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadTripleTapAction(context)
            GlassGesture.SWIPE_FORWARD -> activeGlasses?.swipeForwardAction?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadSwipeForwardAction(context)
            GlassGesture.SWIPE_BACKWARD -> activeGlasses?.swipeBackwardAction?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadSwipeBackwardAction(context)
            GlassGesture.LONG_PRESS -> activeGlasses?.longPressAction?.takeIf { it.isNotBlank() }
                ?: Prefs.touchpadLongPressAction(context)
            GlassGesture.ACTION_BUTTON -> GestureAction.HUD_DASHBOARD.id
            GlassGesture.UNKNOWN -> GestureAction.NONE.id
        }
    }

    @JvmStatic
    fun getActionButtonMapping(context: Context?): String {
        if (context == null) return "VOICE_AI_FIXED"
        val activeGlasses = runCatching {
            BluetoothDeviceManager.getInstance(context).getActiveGlasses()
        }.getOrNull()
        return activeGlasses?.actionButtonAction?.takeIf { it.isNotBlank() }
            ?: Prefs.glassesActionButtonAction(context)
    }

    @JvmStatic
    fun getActionForGesture(context: Context?, gesture: GlassGesture): GestureAction {
        val actionId = getRawActionIdForGesture(context, gesture)
        return GestureAction.fromId(actionId)
    }

    @JvmStatic
    @JvmOverloads
    fun handleGesture(
        context: Context?,
        gesture: GlassGesture,
        rawCode: Int = gesture.code,
        executor: ActionExecutor?,
        eventTime: Long = -1L
    ) {
        if (executor == null || gesture == GlassGesture.UNKNOWN) return

        val now = timeProvider()

        val isPhysicalButton = gesture == GlassGesture.ACTION_BUTTON || rawCode == 230 || rawCode == 231 || rawCode == 202

        // 1. If AI conversation is currently listening or speaking, suppress touchpad gestures
        if (!isPhysicalButton && com.myvu.client.ai.AiConversation.isConversationActive) {
            LogBus.log("Touchpad gesture ignored ($gesture, code=$rawCode) -- suppressed during active AI conversation")
            return
        }

        // 1b. If physical button was recently pressed, suppress concurrent temple gestures
        if (!isPhysicalButton && lastPhysicalButtonTime > 0L && (now - lastPhysicalButtonTime) in 0 until PHYSICAL_BUTTON_SUPPRESSION_MS) {
            LogBus.log("Touchpad gesture ignored ($gesture, code=$rawCode) -- suppressed by recent physical button press (${now - lastPhysicalButtonTime}ms ago)")
            return
        }

        // 2. Physical Action Button direct handling (codes 202, 230, 231, or ACTION_BUTTON)
        if (isPhysicalButton) {
            resetTapAccumulator()
            lastPhysicalButtonTime = now
            lastPhysicalKeyEventTime = now
            lastTriggerTime = now

            if (rawCode == 230 || rawCode == 202 || (gesture == GlassGesture.ACTION_BUTTON && rawCode != 231)) {
                LogBus.log("Physical action button short press (code=$rawCode) -> HUD Dashboard")
                executor.executeHudDashboard()
            } else {
                // rawCode 231 or Action Button Long Press
                val actionBtnMapping = getActionButtonMapping(context)
                LogBus.log("Physical action button long press (code=$rawCode) -> $actionBtnMapping")
                when (GestureAction.fromId(actionBtnMapping)) {
                    GestureAction.LAUNCH_GEMINI -> executor.executeGeminiAssistant()
                    GestureAction.LAUNCH_GEMINI_LIVE -> executor.executeGeminiLive()
                    GestureAction.LAUNCH_PHONE_ASSISTANT -> executor.executePhoneAssistant()
                    else -> executor.executeVoiceAgentAura()
                }
            }
            return
        }

        // Software double-tap and triple-tap detection:
        // Flyme XR glasses frequently send consecutive TAP events (code 210 / 200 / 1)
        // across separate packets instead of hardware synthesizing DOUBLE_TAP (211) or TRIPLE_TAP (3).
        if (gesture == GlassGesture.TAP) {
            val dtFromLastTap = if (lastTapEventTime > 0L && eventTime > 0L) {
                Math.abs(eventTime - lastTapEventTime)
            } else if (lastTapTime != 0L) {
                Math.abs(now - lastTapTime)
            } else {
                Long.MAX_VALUE
            }

            // The glasses stamp events in whole seconds: two real taps 300ms apart usually share a stamp
            // (dt == 0), so below-30ms only means "bounce" when the stamps carry sub-second precision.
            val coarseStamps = isWholeSecondStamp(eventTime) && isWholeSecondStamp(lastTapEventTime)
            if (lastTapTime != 0L && !coarseStamps && dtFromLastTap < DOUBLE_TAP_MIN_INTERVAL_MS) {
                // Electrical contact bounce: ignore without disturbing pending tap timer
                LogBus.trace("Contact bounce tap ignored (${dtFromLastTap}ms < ${DOUBLE_TAP_MIN_INTERVAL_MS}ms)")
                return
            }

            val doubleTapActionId = getRawActionIdForGesture(context, GlassGesture.DOUBLE_TAP)
            val doubleTapAction = GestureAction.fromId(doubleTapActionId)
            val tripleTapActionId = getRawActionIdForGesture(context, GlassGesture.TRIPLE_TAP)
            val tripleTapAction = GestureAction.fromId(tripleTapActionId)
            val hasDouble = doubleTapAction != GestureAction.NONE
            val hasTriple = tripleTapAction != GestureAction.NONE

            if (accumulatedTapCount == 2 && dtFromLastTap <= TRIPLE_TAP_MAX_INTERVAL_MS) {
                resetTapAccumulator()
                if (hasTriple) {
                    LogBus.log("Software synthesized TRIPLE_TAP from 3 consecutive TAPs (${dtFromLastTap}ms apart)")
                    dispatchAction(context, GlassGesture.TRIPLE_TAP, rawCode, tripleTapActionId, tripleTapAction, executor, now)
                } else {
                    LogBus.trace("3 consecutive TAPs ignored -- TRIPLE_TAP mapped to NONE")
                    executor.executeNone()
                }
                return
            } else if (accumulatedTapCount == 1 && dtFromLastTap <= DOUBLE_TAP_MAX_INTERVAL_MS) {
                cancelPendingTap()
                accumulatedTapCount = 2
                lastTapTime = now
                lastTapEventTime = eventTime

                if (!hasTriple) {
                    accumulatedTapCount = 0
                    lastTapTime = 0L
                    lastTapEventTime = -1L
                    if (hasDouble) {
                        LogBus.log("Software synthesized DOUBLE_TAP from 2 consecutive TAPs (${dtFromLastTap}ms apart)")
                        dispatchAction(context, GlassGesture.DOUBLE_TAP, rawCode, doubleTapActionId, doubleTapAction, executor, now)
                    } else {
                        executor.executeNone()
                    }
                    return
                }

                // Wait briefly so a 3rd tap can promote this sequence to TRIPLE_TAP without firing DOUBLE_TAP prematurely.
                val task = Runnable {
                    pendingTapRunnable = null
                    accumulatedTapCount = 0
                    lastTapTime = 0L
                    lastTapEventTime = -1L
                    if (hasDouble) {
                        LogBus.log("Committed software DOUBLE_TAP after multi-tap window")
                        dispatchAction(context, GlassGesture.DOUBLE_TAP, rawCode, doubleTapActionId, doubleTapAction, executor, timeProvider())
                    } else {
                        executor.executeNone()
                    }
                }
                pendingTapRunnable = task
                tapScheduler.schedule(tapCommitDelayMs, task)
                return
            } else if (hasDouble || hasTriple) {
                cancelPendingTap()
                accumulatedTapCount = 1
                lastTapTime = now
                lastTapEventTime = eventTime

                val tapActionId = getRawActionIdForGesture(context, GlassGesture.TAP)
                val tapAction = GestureAction.fromId(tapActionId)
                val task = Runnable {
                    pendingTapRunnable = null
                    accumulatedTapCount = 0
                    lastTapTime = 0L
                    lastTapEventTime = -1L
                    val commitTime = timeProvider()
                    if (tapAction == GestureAction.NONE || tapAction == GestureAction.HUD_DASHBOARD) {
                        LogBus.log("Touchpad gesture committed ($gesture, code=$rawCode) -> Action: ${tapAction.id}")
                        if (tapAction == GestureAction.HUD_DASHBOARD) executor.executeHudDashboard() else executor.executeNone()
                    } else if (commitTime - lastTriggerTime >= DEBOUNCE_MS) {
                        dispatchAction(context, GlassGesture.TAP, rawCode, tapActionId, tapAction, executor, commitTime)
                    }
                }
                pendingTapRunnable = task
                tapScheduler.schedule(tapCommitDelayMs, task)
                return
            } else {
                resetTapAccumulator()
            }
        } else {
            // Any non-TAP gesture resets software multi-tap accumulator
            resetTapAccumulator()
        }

        val rawActionId = getRawActionIdForGesture(context, gesture)
        val action = GestureAction.fromId(rawActionId)

        // If action is NONE or HUD_DASHBOARD, do not trigger debounce so legitimate subsequent gestures are not swallowed
        if (action == GestureAction.NONE || action == GestureAction.HUD_DASHBOARD) {
            LogBus.log("Touchpad gesture received ($gesture, code=$rawCode) -> Action: ${action.id}")
            if (action == GestureAction.HUD_DASHBOARD) {
                executor.executeHudDashboard()
            } else {
                executor.executeNone()
            }
            return
        }

        // Apply debounce only for non-NONE actions
        if (now - lastTriggerTime < DEBOUNCE_MS) {
            LogBus.trace("Touchpad gesture ignored -- debounce (" + (now - lastTriggerTime) + "ms)")
            return
        }

        dispatchAction(context, gesture, rawCode, rawActionId, action, executor, now)
    }

    private fun dispatchAction(
        context: Context?,
        gesture: GlassGesture,
        rawCode: Int,
        rawActionId: String,
        action: GestureAction,
        executor: ActionExecutor,
        now: Long
    ) {
        lastTriggerTime = now

        if (executor.interceptGesture(gesture)) {
            LogBus.log("Touchpad gesture ($gesture, code=$rawCode) consumed by executor")
            return
        }

        if (GestureAction.isAppAction(rawActionId)) {
            val pkg = GestureAction.getAppPackage(rawActionId)
            if (!pkg.isNullOrEmpty()) {
                LogBus.log("Touchpad gesture ($gesture, code=$rawCode) -> Launch App: $pkg")
                executor.executeLaunchApp(pkg)
                return
            }
        }

        LogBus.log("Touchpad gesture received ($gesture, code=$rawCode) -> Action: ${action.id} (${action.name})")

        when (action) {
            GestureAction.NONE -> executor.executeNone()
            GestureAction.HUD_DASHBOARD -> executor.executeHudDashboard()
            GestureAction.VOICE_AGENT_AURA -> executor.executeVoiceAgentAura()
            GestureAction.LAUNCH_GEMINI -> executor.executeGeminiAssistant()
            GestureAction.LAUNCH_GEMINI_LIVE -> executor.executeGeminiLive()
            GestureAction.LAUNCH_PHONE_ASSISTANT -> executor.executePhoneAssistant()
            GestureAction.CREATE_AI_NOTE -> executor.executeCreateAiNote()
            GestureAction.DAILY_BRIEFING -> executor.executeDailyBriefing()
            GestureAction.READ_UNREAD_NOTIFICATIONS -> executor.executeReadUnreadNotifications()
            GestureAction.LAUNCH_APP -> {
                val pkg = GestureAction.getAppPackage(rawActionId)
                if (!pkg.isNullOrEmpty()) {
                    executor.executeLaunchApp(pkg)
                } else {
                    executor.executeNone()
                }
            }
            GestureAction.LAUNCH_LOCAL_AI -> executor.executeAiAssistant(rawCode)
            GestureAction.MEDIA_PLAY_PAUSE -> executor.executeMediaPlayPause()
            GestureAction.MEDIA_NEXT -> executor.executeMediaNext()
            GestureAction.MEDIA_PREV -> executor.executeMediaPrevious()
            GestureAction.WEATHER_SYNC -> executor.executeWeatherSync()
            GestureAction.TOGGLE_MIRROR -> executor.executeToggleMirror()
            GestureAction.OPEN_TELEPROMPTER -> executor.executeOpenTeleprompter()
            GestureAction.ZEN_MODE -> executor.executeZenMode()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun handleTrigger(context: Context?, code: Int, executor: ActionExecutor?, eventTime: Long = -1L) {
        val gesture = GlassGesture.fromCode(code)
        handleGesture(context, gesture, code, executor, eventTime)
    }

    @JvmStatic
    fun launchAuraVoiceChat(context: Context?) {
        if (context == null) return
        val appContext = context.applicationContext
        val isLocked = LockScreenHelper.isDeviceLocked(appContext)
        runCatching {
            LockScreenHelper.wakeUpScreen(appContext, "MYVU:AuraVoiceChat", 20000L)
        }
        val intent = Intent(appContext, ChatActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(ChatActivity.EXTRA_AUTO_START_STT, true)
        }
        try {
            if (isLocked) {
                SendTrampolineActivity.launchWithKeyguardDismiss(appContext, intent)
            } else {
                appContext.startActivity(intent)
            }
        } catch (e: Exception) {
            LogBus.warn("Could not launch ChatActivity: ${e.message}")
        }
    }

    @JvmStatic
    fun launchAiNoteRecorder(context: Context?) {
        if (context == null) return
        val appContext = context.applicationContext
        val isLocked = LockScreenHelper.isDeviceLocked(appContext)
        runCatching {
            LockScreenHelper.wakeUpScreen(appContext, "MYVU:CreateAiNote", 20000L)
        }
        val intent = Intent(appContext, VoiceRecorderActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("AUTO_START_RECORDING", true)
        }
        try {
            if (isLocked) {
                SendTrampolineActivity.launchWithKeyguardDismiss(appContext, intent)
            } else {
                appContext.startActivity(intent)
            }
        } catch (e: Exception) {
            LogBus.warn("Could not launch VoiceRecorderActivity: ${e.message}")
        }
    }

    /**
     * Wakes up the phone screen, connects Bluetooth SCO / LE Audio microphone from the active
     * Bluetooth device, and launches Gemini Voice listening or continuous Gemini Live.
     *
     * Repeating a Gemini Live trigger while a Live session is active cleanly releases the
     * Bluetooth audio session (toggle stop).
     */
    @JvmStatic
    @JvmOverloads
    fun launchGeminiAssistant(context: Context?, isLive: Boolean = false) {
        if (context == null) return
        val appContext = context.applicationContext

        if (isLive && GeminiAudioRouter.isLiveSessionActive()) {
            LogBus.log("TouchGestureManager -> Gemini Live already active; stopping Bluetooth audio session (toggle)")
            GeminiAudioRouter.stopSession(appContext, "gesture_toggle")
            return
        }

        val isLocked = LockScreenHelper.isDeviceLocked(appContext)

        // 1. Wake up screen (do not schedule aggressive 60s re-lock during continuous Live setup)
        try {
            LockScreenHelper.wakeUpScreen(
                appContext,
                "MYVU:GeminiVoiceAssistant",
                if (isLive) 60000L else 15000L,
                autoReLock = !isLive
            )
        } catch (e: Exception) {
            LogBus.warn("LockScreen wakeUp error: ${e.message}")
        }

        // 2. Resolve active Bluetooth device and wait briefly for SCO / LE Headset readiness before opening Gemini UI
        val preferredBtDevice = runCatching {
            BluetoothDeviceManager.getInstance(appContext).getPreferredAudioTarget()
        }.getOrNull()

        val mode = if (isLive) GeminiAudioSessionMode.LIVE_CONTINUOUS else GeminiAudioSessionMode.VOICE_TURN
        GeminiAudioRouter.startSession(appContext, mode, preferredBtDevice) {
            launchGeminiTargetUi(appContext, isLive, isLocked)
        }
    }

    internal fun launchGeminiTargetUi(appContext: Context, isLive: Boolean, isLocked: Boolean) {
        // Trigger Accessibility auto-clicker for Gemini Live or Voice Mic
        if (isLive) {
            AutoSendAccessibilityService.triggerGeminiLiveAutoStart(isDeviceLocked = isLocked)
        } else {
            AutoSendAccessibilityService.triggerGeminiVoiceAutoStart(isDeviceLocked = isLocked)
        }

        val fallbackIntent = resolveAssistantFallbackIntent(appContext)
        val bardLaunchIntent = runCatching {
            appContext.packageManager.getLaunchIntentForPackage(GEMINI_PACKAGE)
        }.getOrNull()?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
        }

        if (bardLaunchIntent != null) {
            try {
                if (isLocked) {
                    SendTrampolineActivity.launchWithKeyguardDismiss(
                        appContext,
                        bardLaunchIntent,
                        fallbackIntent = fallbackIntent
                    )
                    LogBus.log("Launched Gemini app (locked flow, isLive=$isLive) via SendTrampolineActivity")
                } else {
                    appContext.startActivity(bardLaunchIntent)
                    LogBus.log("Launched Gemini app directly (unlocked flow, isLive=$isLive)")
                }
                return
            } catch (e: Exception) {
                LogBus.warn("Could not launch $GEMINI_PACKAGE: ${e.message}")
            }
        }

        if (fallbackIntent != null) {
            try {
                if (isLocked) {
                    SendTrampolineActivity.launchWithKeyguardDismiss(appContext, fallbackIntent)
                } else {
                    appContext.startActivity(fallbackIntent)
                }
                LogBus.log("Launched Gemini assistant fallback (${fallbackIntent.action}, isLive=$isLive)")
            } catch (e: Exception) {
                LogBus.warn("Could not launch assistant fallback: ${e.message}")
            }
        } else {
            LogBus.warn("No Gemini app or system voice assistant intent could be resolved")
        }
    }

    private fun resolveAssistantFallbackIntent(appContext: Context): Intent? {
        val pm = appContext.packageManager
        val candidates = listOf(
            Intent(Intent.ACTION_VOICE_COMMAND).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            Intent(Intent.ACTION_ASSIST).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            Intent(RecognizerIntent.ACTION_VOICE_SEARCH_HANDS_FREE).apply {
                putExtra(RecognizerIntent.EXTRA_SECURE, true)
                putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 2500L)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        )
        return candidates.firstOrNull { it.resolveActivity(pm) != null }
    }

    private const val GEMINI_PACKAGE = "com.google.android.apps.bard"

    @JvmStatic
    fun launchPhoneAssistant(context: Context?) {
        if (context == null) return
        val appContext = context.applicationContext
        try {
            LockScreenHelper.wakeUpScreen(
                appContext,
                "MYVU:PhoneVoiceAssistant",
                15000L
            )
        } catch (e: Exception) {
            LogBus.warn("Could not wake up screen for phone assistant: ${e.message}")
        }

        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        try {
            if (am != null) {
                val now = SystemClock.uptimeMillis()
                val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOICE_ASSIST, 0)
                val up = KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOICE_ASSIST, 0)
                am.dispatchMediaKeyEvent(down)
                am.dispatchMediaKeyEvent(up)
                LogBus.log("Dispatched KEYCODE_VOICE_ASSIST for Phone Assistant")
            }
        } catch (e: Exception) {
            LogBus.warn("Could not dispatch KEYCODE_VOICE_ASSIST: ${e.message}")
        }

        try {
            val voiceIntent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            if (voiceIntent.resolveActivity(appContext.packageManager) != null) {
                SendTrampolineActivity.launchWithKeyguardDismiss(appContext, voiceIntent)
                LogBus.log("Launched Phone Assistant via ACTION_VOICE_COMMAND")
                return
            }
        } catch (e: Exception) {
            LogBus.warn("Could not launch ACTION_VOICE_COMMAND for Phone Assistant: ${e.message}")
        }

        try {
            val assistIntent = Intent(Intent.ACTION_ASSIST).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            if (assistIntent.resolveActivity(appContext.packageManager) != null) {
                SendTrampolineActivity.launchWithKeyguardDismiss(appContext, assistIntent)
                LogBus.log("Launched Phone Assistant via ACTION_ASSIST")
            }
        } catch (e: Exception) {
            LogBus.warn("Could not launch ACTION_ASSIST for Phone Assistant: ${e.message}")
        }
    }

    @JvmStatic
    fun launchApp(context: Context?, packageName: String) {
        if (context == null || packageName.isBlank()) return
        val appContext = context.applicationContext
        try {
            LockScreenHelper.wakeUpScreen(
                appContext,
                "MYVU:LaunchApp:$packageName",
                10000L
            )
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                SendTrampolineActivity.launchWithKeyguardDismiss(appContext, launchIntent)
                LogBus.log("Launched app via SendTrampolineActivity: $packageName")
            } else {
                LogBus.warn("No launch intent found for package: $packageName")
            }
        } catch (e: Exception) {
            LogBus.error("Failed to launch app $packageName", e)
        }
    }

    @JvmStatic
    fun sendMediaKey(context: Context?, keyCode: Int) {
        if (context == null) return
        try {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (am != null) {
                val now = SystemClock.uptimeMillis()
                val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
                val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
                // Sin supresión, la tecla re-despachada vuelve a nuestra propia MediaSession (prioridad) y genera un bucle.
                com.myvu.client.service.MyvuService.suppressExternalMediaButtonLoop {
                    am.dispatchMediaKeyEvent(down)
                    am.dispatchMediaKeyEvent(up)
                }
                LogBus.log("TouchGestureManager -> Sent media key $keyCode")
            }
        } catch (e: Exception) {
            LogBus.error("Could not send media key $keyCode", e)
        }
    }
}
