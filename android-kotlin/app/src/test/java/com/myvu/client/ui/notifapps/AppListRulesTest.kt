package com.myvu.client.ui.notifapps

import org.junit.Assert.assertEquals
import org.junit.Test

class AppListRulesTest {
    private fun row(pkg: String, label: String) = AppRow(pkg, label, null)
    private val rows = listOf(row("com.b", "Beta"), row("com.a", "Alfa"), row("org.c", "Carta"))

    @Test fun emptyQueryKeepsEverything() = assertEquals(3, AppListRules.filter(rows, "  ").size)

    @Test fun searchMatchesLabelOrPackageIgnoringCase() {
        assertEquals(listOf("Alfa"), AppListRules.filter(rows, "ALF").map { it.label })
        assertEquals(listOf("Carta"), AppListRules.filter(rows, "org.").map { it.label })
    }

    @Test fun allowedAppsComeFirstThenAlphabetical() {
        val sorted = AppListRules.sort(rows, setOf("org.c"))
        assertEquals(listOf("Carta", "Alfa", "Beta"), sorted.map { it.label })
    }

    @Test fun summaryHandlesPlurals() {
        assertEquals("Ninguna app seleccionada: no se refleja nada en las gafas.", AppListRules.summary(0))
        assertEquals("1 app reflejará sus notificaciones en las gafas.", AppListRules.summary(1))
        assertEquals("3 apps reflejarán sus notificaciones en las gafas.", AppListRules.summary(3))
    }
}
