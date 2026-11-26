package com.myvu.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSummaryCategoryTest {
    private val blocked = setOf("android", "com.android.systemui", "com.myvu.client")

    @Test
    fun genericSummaryKeepsGoogleAndroidApps() {
        assertTrue(MirrorNotificationListener.matchesSummaryCategory("", "com.google.android.gm", blocked))
        assertTrue(MirrorNotificationListener.matchesSummaryCategory("", "com.google.android.apps.messaging", blocked))
        assertTrue(MirrorNotificationListener.matchesSummaryCategory("", "com.whatsapp", blocked))
    }

    @Test
    fun genericSummaryDropsBlockedPackages() {
        assertFalse(MirrorNotificationListener.matchesSummaryCategory("", "android", blocked))
        assertFalse(MirrorNotificationListener.matchesSummaryCategory("", "com.android.systemui", blocked))
        assertFalse(MirrorNotificationListener.matchesSummaryCategory("", "com.myvu.client", blocked))
    }

    @Test
    fun categorySummariesStillMatchTheirApps() {
        assertTrue(MirrorNotificationListener.matchesSummaryCategory("correo", "com.google.android.gm", blocked))
        assertTrue(MirrorNotificationListener.matchesSummaryCategory("whatsapp", "com.whatsapp", blocked))
        assertFalse(MirrorNotificationListener.matchesSummaryCategory("telegram", "com.whatsapp", blocked))
    }
}
