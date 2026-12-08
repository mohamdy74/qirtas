package com.qirtas.scanner.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = InkBlue,
    onPrimary = Color.White,
    secondary = AmberAccent,
    onSecondary = InkText,
    tertiary = ScanGreen,
    background = PaperWhite,
    onBackground = InkText,
    surface = PaperCard,
    onSurface = InkText,
    surfaceVariant = Color(0xFFECE7DB),
    onSurfaceVariant = MutedText
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FA8D0),
    onPrimary = InkBlueDark,
    secondary = AmberAccent,
    onSecondary = InkText,
    tertiary = ScanGreen,
    background = Color(0xFF12141F),
    onBackground = Color(0xFFEDEAE0),
    surface = Color(0xFF1C1F2E),
    onSurface = Color(0xFFEDEAE0),
    surfaceVariant = Color(0xFF2A2E42),
    onSurfaceVariant = Color(0xFFA8A29A)
)

@Composable
fun QirtasTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
