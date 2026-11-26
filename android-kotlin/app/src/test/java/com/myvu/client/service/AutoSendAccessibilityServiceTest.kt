package com.myvu.client.service

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoSendAccessibilityServiceTest {

    private class FakeTreeNode(
        pkg: String = "com.google.android.googlequicksearchbox",
        desc: String? = null,
        visible: Boolean = true,
        clickable: Boolean = false
    ) : AccessibilityNodeInfo() {
        private val children = mutableListOf<AccessibilityNodeInfo>()
        var clickCount = 0

        init {
            packageName = pkg
            contentDescription = desc
            isVisibleToUser = visible
            isClickable = clickable
        }

        fun addTestChild(child: AccessibilityNodeInfo) {
            children.add(child)
        }

        override fun getChildCount(): Int = children.size
        override fun getChild(index: Int): AccessibilityNodeInfo? = children.getOrNull(index)
        override fun performAction(action: Int): Boolean {
            if (action == ACTION_CLICK && isClickable) {
                clickCount++
                return true
            }
            return false
        }
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        AutoSendAccessibilityService.isAutoSendActive = false
        AutoSendAccessibilityService.isAutoCallActive = false
        AutoSendAccessibilityService.isGeminiLiveActive = false
        AutoSendAccessibilityService.isGeminiVoiceActive = false
        AutoSendAccessibilityService.targetPackage = null
    }

    @Test
    fun testIsMessagingPackageIdentification() {
        // WhatsApp & Business
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.whatsapp"))
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.whatsapp.w4b"))

        // Telegram
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("org.telegram.messenger"))
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("org.telegram.messenger.web"))

        // SMS / Google Messages / Samsung Messages
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.google.android.apps.messaging"))
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.samsung.android.messaging"))
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.android.mms"))

        // Signal & Facebook Messenger
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("org.thoughtcrime.securesms"))
        assertTrue(AutoSendAccessibilityService.isMessagingPackage("com.facebook.orca"))

        // Non-messaging apps
        assertFalse(AutoSendAccessibilityService.isMessagingPackage("com.google.android.youtube"))
        assertFalse(AutoSendAccessibilityService.isMessagingPackage("com.spotify.music"))
        assertFalse(AutoSendAccessibilityService.isMessagingPackage("com.android.settings"))
    }

    @Test
    fun testTriggerAutoSendWindowDurations() {
        val now = System.currentTimeMillis()

        // Unlocked device default: 15s
        AutoSendAccessibilityService.triggerAutoSend("com.whatsapp", isDeviceLocked = false)
        assertTrue(AutoSendAccessibilityService.isAutoSendActive)
        assertEquals("com.whatsapp", AutoSendAccessibilityService.targetPackage)
        assertTrue(AutoSendAccessibilityService.autoSendExpiresAt >= now + 14000L)
        assertTrue(AutoSendAccessibilityService.autoSendExpiresAt <= now + 16000L)

        // Locked device default: 45s
        AutoSendAccessibilityService.triggerAutoSend("com.google.android.apps.messaging", isDeviceLocked = true)
        assertTrue(AutoSendAccessibilityService.isAutoSendActive)
        assertEquals("com.google.android.apps.messaging", AutoSendAccessibilityService.targetPackage)
        assertTrue(AutoSendAccessibilityService.autoSendExpiresAt >= now + 44000L)
        assertTrue(AutoSendAccessibilityService.autoSendExpiresAt <= now + 46000L)
    }

    @Test
    fun testNullRootSafeReturn() {
        val service = AutoSendAccessibilityService()
        assertFalse(service.findAndClickSendButton(null, "com.whatsapp"))
        assertFalse(service.findAndClickSendButton(null, isWhatsApp = true))
        assertFalse(service.findAndClickSendButton(null, isWhatsApp = false))
    }

    @Test
    fun testAccessibilityServiceCheckSafelyHandlesContext() {
        // Should not crash and return false in test environment when no service is running
        AutoSendAccessibilityService.activeInstance = null
        val isEnabled = AutoSendAccessibilityService.isAccessibilityServiceEnabled(context)
        assertFalse(isEnabled)
    }

    @Test
    fun testAutoEnableIfPermittedAndWatchdog() {
        val enabled = AutoSendAccessibilityService.autoEnableIfPermitted(context)
        assertTrue(enabled)

        AutoSendAccessibilityService.notifyAccessibilityDisabled(context)
        AutoSendAccessibilityService.cancelDisabledNotification(context)

        val result = AutoSendAccessibilityService.checkAndRestoreOrNotify(context)
        // With settings updated, checkAndRestoreOrNotify handles without crashing
        assertNotNull(result)
    }

    @Test
    fun testActiveInstanceBypassesSettingsCheck() {
        AutoSendAccessibilityService.activeInstance = null
        assertFalse(AutoSendAccessibilityService.isAccessibilityServiceEnabled(context))
        val mockService = AutoSendAccessibilityService()
        AutoSendAccessibilityService.activeInstance = mockService
        assertTrue(AutoSendAccessibilityService.isAccessibilityServiceEnabled(context))
        AutoSendAccessibilityService.activeInstance = null
    }

    @Test
    fun testIsTapPointWithinScreenRejectsNegativeZeroAndOutOfBounds() {
        assertFalse(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(-80, 100, -10, 160), 1080, 2400))
        assertFalse(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(100, -90, 200, -10), 1080, 2400))
        assertFalse(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(100, 100, 100, 100), 1080, 2400))
        assertFalse(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(1200, 100, 1300, 200), 1080, 2400))
        assertFalse(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(100, 2500, 200, 2600), 1080, 2400))
        assertTrue(AutoSendAccessibilityService.isTapPointWithinScreen(Rect(400, 1800, 520, 1920), 1080, 2400))
    }

    @Test
    @Suppress("DEPRECATION")
    fun testPerformSafeCoordinateTapRejectsOffscreenNodeWithoutThrowing() {
        val service = Robolectric.buildService(AutoSendAccessibilityService::class.java).create().get()
        val offscreenNode = AccessibilityNodeInfo.obtain().apply {
            setBoundsInScreen(Rect(-120, -60, -20, -10))
        }
        assertFalse(service.performSafeCoordinateTap(offscreenNode, "offscreen_test"))
        service.onAccessibilityEvent(null)
    }

    @Test
    fun testFindAndClickGeminiLiveButtonTraversesDeepTreeAndIgnoresInvisibleNodes() {
        val service = Robolectric.buildService(AutoSendAccessibilityService::class.java).create().get()
        val root = FakeTreeNode(desc = "root")
        // Add 200 dummy siblings (> old 160-node BFS limit) plus an invisible decoy
        repeat(200) { idx ->
            root.addTestChild(FakeTreeNode(desc = "item_$idx"))
        }
        val invisibleDecoy = FakeTreeNode(desc = "Usar Live", visible = false, clickable = true)
        val visibleLiveBtn = FakeTreeNode(desc = "Usar Live", visible = true, clickable = true)
        root.addTestChild(invisibleDecoy)
        root.addTestChild(visibleLiveBtn)

        assertTrue(service.findAndClickGeminiLiveButton(root))
        assertEquals(0, invisibleDecoy.clickCount)
        assertEquals(1, visibleLiveBtn.clickCount)
    }

    @Test
    fun testHasPendingUnlockAutomationOnlyWhenAutomationActive() {
        assertFalse(AutoSendAccessibilityService.hasPendingUnlockAutomation())

        AutoSendAccessibilityService.isAutoCallActive = true
        assertTrue(AutoSendAccessibilityService.hasPendingUnlockAutomation())
        AutoSendAccessibilityService.isAutoCallActive = false

        AutoSendAccessibilityService.isGeminiLiveActive = true
        assertTrue(AutoSendAccessibilityService.hasPendingUnlockAutomation())
        AutoSendAccessibilityService.isGeminiLiveActive = false

        assertFalse(AutoSendAccessibilityService.hasPendingUnlockAutomation())
    }
}
