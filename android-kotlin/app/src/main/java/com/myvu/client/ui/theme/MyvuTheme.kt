package com.myvu.client.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Blue = Color(0xFF007AFF)

private val Light = lightColorScheme(
    primary = Blue,
    background = Color(0xFFF2F2F7),
    surface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF)
)

private val Dark = darkColorScheme(
    primary = Color(0xFF0A84FF),
    background = Color(0xFF000000),
    surface = Color(0xFF1C1C1E),
    surfaceContainer = Color(0xFF1C1C1E)
)

/** Tema Compose alineado con el tema XML (azul iOS). Sigue el modo oscuro que AppCompat ya aplica según Prefs. */
@Composable
fun MyvuTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
