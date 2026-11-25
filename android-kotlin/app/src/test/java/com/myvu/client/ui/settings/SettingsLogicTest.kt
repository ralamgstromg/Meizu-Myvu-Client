package com.myvu.client.ui.settings

import android.net.Uri
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.robolectric.Shadows.shadowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsLogicTest {

    @Test fun relockLabelShowsMinutesOnlyForWholeMinutes() {
        assertEquals("45 s", relockLabel(45))
        assertEquals("60 s (1 min)", relockLabel(60))
        assertEquals("300 s (5 min)", relockLabel(300))
    }

    @Test fun everyRouteHasUniqueTitle() {
        val titles = SettingsRoute.entries.map { it.title }
        assertEquals(titles.size, titles.toSet().size)
        assertEquals(6, titles.size)
    }

    @Test fun restoringFromAnUnreadableUriReportsFailureAndReleasesTheUi() {
        val vm = BackupViewModel(RuntimeEnvironment.getApplication())
        val events = mutableListOf<BackupEvent>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { vm.events.collect { events += it } }
        vm.restoreFromUri(Uri.parse("content://no.such.provider/backup.zip"))
        // El trabajo pasa por IO y vuelve al hilo principal: se bombea el looper hasta que termine.
        var tries = 0
        while ((events.isEmpty() || vm.state.value.busy) && tries++ < 200) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        job.cancel()
        assertTrue(events.firstOrNull() is BackupEvent.Failed)
        // Tras fallar, los botones no deben quedar bloqueados.
        assertFalse(vm.state.value.busy)
    }
}
