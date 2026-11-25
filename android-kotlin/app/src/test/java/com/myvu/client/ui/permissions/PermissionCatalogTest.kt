package com.myvu.client.ui.permissions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCatalogTest {
    @Test fun modernAndroidListsEveryEntry() {
        val titles = PermissionCatalog.items(34).map { it.title }
        assertTrue(titles.containsAll(listOf("Bluetooth", "Notificaciones", "Micrófono", "Alarmas exactas", "Sin restricción de batería")))
        assertTrue(PermissionCatalog.items(34).size > 8)
    }

    @Test fun oldAndroidSkipsNewPermissions() {
        val titles = PermissionCatalog.items(29).map { it.title }
        assertFalse("Bluetooth" in titles)
        assertFalse("Notificaciones" in titles)
        assertFalse("Alarmas exactas" in titles)
        assertTrue("Micrófono" in titles)
    }

    @Test fun titlesAreUniqueBecauseTheyKeyTheList() {
        val titles = PermissionCatalog.items(34).map { it.title }
        assertEquals(titles.size, titles.toSet().size)
    }

    @Test fun essentialItemsAreBluetoothNotificationsAndMic() {
        assertEquals(
            listOf("Bluetooth", "Notificaciones", "Micrófono"),
            PermissionCatalog.items(34).filter { it.essential }.map { it.title }
        )
    }

    @Test fun essentialRuntimeDependsOnSdk() {
        assertEquals(1, PermissionCatalog.essentialRuntime(28).size)
        assertEquals(3, PermissionCatalog.essentialRuntime(34).size)
    }
}
