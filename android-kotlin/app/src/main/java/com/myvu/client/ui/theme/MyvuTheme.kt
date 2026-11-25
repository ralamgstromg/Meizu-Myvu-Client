package com.myvu.client.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
data class MyvuSemanticColors(
    val success: Color,
    val onSuccess: Color,
    val successContainer: Color,
    val warning: Color,
    val onWarning: Color,
    val warningContainer: Color,
    val info: Color,
    val onInfo: Color,
    val infoContainer: Color,
    val cardElevated: Color,
    val dividerSubtle: Color
)

private val LightSemantic = MyvuSemanticColors(
    success = Color(0xFF1F9D55),
    onSuccess = Color(0xFFFFFFFF),
    successContainer = Color(0xFFE5F6EC),
    warning = Color(0xFFD97706),
    onWarning = Color(0xFFFFFFFF),
    warningContainer = Color(0xFFFEF3C7),
    info = Color(0xFF007AFF),
    onInfo = Color(0xFFFFFFFF),
    infoContainer = Color(0xFFE5F1FF),
    cardElevated = Color(0xFFFFFFFF),
    dividerSubtle = Color(0xFFE5E5EA)
)

private val DarkSemantic = MyvuSemanticColors(
    success = Color(0xFF34C759),
    onSuccess = Color(0xFF06210E),
    successContainer = Color(0xFF133A22),
    warning = Color(0xFFFF9F0A),
    onWarning = Color(0xFF281800),
    warningContainer = Color(0xFF3A280A),
    info = Color(0xFF0A84FF),
    onInfo = Color(0xFFFFFFFF),
    infoContainer = Color(0xFF102A45),
    cardElevated = Color(0xFF2C2C2E),
    dividerSubtle = Color(0xFF2C2C2E)
)

private val LocalMyvuColors = staticCompositionLocalOf { LightSemantic }

private val LightColors = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = Color(0xFF002B5B),
    secondary = Color(0xFF5856D6),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8E7FA),
    onSecondaryContainer = Color(0xFF1D1B5E),
    tertiary = Color(0xFF00A8A8),
    tertiaryContainer = Color(0xFFDDF5F5),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFE5E5EA),
    onSurfaceVariant = Color(0xFF636366),
    surfaceContainer = Color(0xFFFFFFFF),
    outline = Color(0xFFD1D1D6),
    error = Color(0xFFFF3B30),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFE5E5),
    onErrorContainer = Color(0xFF7F1D1D)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF0A84FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF13355B),
    onPrimaryContainer = Color(0xFFD2E6FF),
    secondary = Color(0xFF7D7AFF),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF28265C),
    onSecondaryContainer = Color(0xFFE2E1FF),
    tertiary = Color(0xFF30D5C8),
    tertiaryContainer = Color(0xFF103836),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F7),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFFAEAEB2),
    surfaceContainer = Color(0xFF1C1C1E),
    outline = Color(0xFF3A3A3C),
    error = Color(0xFFFF453A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF4C1514),
    onErrorContainer = Color(0xFFFFDAD6)
)

private val MyvuShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp)
)

private val MyvuTypography = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
)

object MyvuTheme {
    val colors: MyvuSemanticColors
        @Composable get() = LocalMyvuColors.current
}

/** Tema Compose unificado (Light/Dark) alineado con el lenguaje visual de MYVU. */
@Composable
fun MyvuTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val semantic = if (dark) DarkSemantic else LightSemantic
    CompositionLocalProvider(LocalMyvuColors provides semantic) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = MyvuTypography,
            shapes = MyvuShapes,
            content = content
        )
    }
}
