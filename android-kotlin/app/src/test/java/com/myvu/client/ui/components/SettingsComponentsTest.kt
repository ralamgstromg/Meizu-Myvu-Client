package com.myvu.client.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Humo de los componentes compartidos: si esto renderiza e interactúa, las pantallas de ajustes también. */
@RunWith(RobolectricTestRunner::class)
class SettingsComponentsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun choiceRowOpensDialogAndReportsSelection() {
        var selected by mutableStateOf("uno")
        compose.setContent {
            ChoiceRow("Elegir", listOf("uno", "dos"), selected, { it }) { selected = it }
        }
        compose.onNodeWithText("Elegir").performClick()
        compose.onNodeWithText("dos").performClick()
        compose.waitForIdle()
        assertEquals("dos", selected)
    }

    @Test
    fun switchRowTogglesOnRowClick() {
        var on by mutableStateOf(false)
        compose.setContent { SwitchRow("Activar", checked = on) { on = it } }
        compose.onNodeWithText("Activar").performClick()
        assertEquals(true, on)
    }

    @Test
    fun segmentedRowSelectsOption() {
        var count by mutableIntStateOf(1)
        compose.setContent { SegmentedRow("Modo", listOf(1, 2, 3), count, { "M$it" }) { count = it } }
        compose.onNodeWithText("M3").performClick()
        assertEquals(3, count)
    }
}
