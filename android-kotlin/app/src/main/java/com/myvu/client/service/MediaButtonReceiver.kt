package com.myvu.client.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import com.myvu.client.core.LogBus

/**
 * Receives external AVRCP / wired headset ACTION_MEDIA_BUTTON broadcasts and routes them
 * safely to [MyvuService] or [HeadphoneGestureManager].
 */
class MediaButtonReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return

        val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) as? KeyEvent
        } ?: return

        LogBus.log("MediaButtonReceiver -> keyCode=${event.keyCode} action=${event.action} device=${event.deviceId}")
        try {
            val handled = MyvuService.dispatchExternalMediaButton(context.applicationContext, event)
            if (handled && isOrderedBroadcast) {
                abortBroadcast()
            }
        } catch (t: Throwable) {
            LogBus.warn("MediaButtonReceiver -> Failed to handle media button (${event.keyCode}): ${t.message}")
        }
    }
}
