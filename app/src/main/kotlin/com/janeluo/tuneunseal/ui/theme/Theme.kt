package com.janeluo.tuneunseal.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Brand tokens mirror the desktop design language:
// dark theme accent red #FF3B5C, light theme accent green #087A4E.
private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF3B5C),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFFFF8A9B),
    background = Color(0xFF121214),
    surface = Color(0xFF1B1B1F),
    onBackground = Color(0xFFF2F2F4),
    onSurface = Color(0xFFF2F2F4),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF087A4E),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF2E9B70),
    background = Color(0xFFF7F8F7),
    surface = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1A1C1B),
    onSurface = Color(0xFF1A1C1B),
)

@Composable
fun TuneUnsealTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
