package com.paperscanner.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val PaperScannerLightColors = lightColorScheme(
    primary = Color(0xFFC8232C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDAD9),
    onPrimaryContainer = Color(0xFF410006),
    secondary = Color(0xFF27272A),
    onSecondary = Color.White,
    background = Color.White,
    onBackground = Color(0xFF18181B),
    surface = Color.White,
    onSurface = Color(0xFF18181B),
    surfaceVariant = Color(0xFFF4F4F2),
    onSurfaceVariant = Color(0xFF52525B),
    outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFB91C1C),
    onError = Color.White
)

/**
 * Always applies the Light / White color scheme regardless of device dark mode settings.
 */
@Composable
fun PaperScannerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PaperScannerLightColors,
        content = content
    )
}
