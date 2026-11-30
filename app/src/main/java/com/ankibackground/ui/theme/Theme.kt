package com.ankibackground.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val Green = Color(0xFF1F5C4A)
private val GreenLight = Color(0xFF3E826C)
private val Sand = Color(0xFFF8F5F0)
private val Ink = Color(0xFF1C1B1A)
private val Amber = Color(0xFFB4690E)
private val Red = Color(0xFF9B2C2C)

private val LightScheme = lightColorScheme(
    primary = Green,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEBDD),
    onPrimaryContainer = Color(0xFF002117),
    secondary = Color(0xFF6B5E3E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF2E2B8),
    onSecondaryContainer = Color(0xFF241A00),
    tertiary = Amber,
    background = Sand,
    onBackground = Ink,
    surface = Color(0xFFFFFBF6),
    onSurface = Ink,
    surfaceVariant = Color(0xFFE7E1D8),
    onSurfaceVariant = Color(0xFF4A463F),
    error = Red,
    outline = Color(0xFF7A756C)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF8FD5B9),
    onPrimary = Color(0xFF00382A),
    primaryContainer = Color(0xFF00513D),
    onPrimaryContainer = Color(0xFFAAEFD2),
    secondary = Color(0xFFD8C58C),
    onSecondary = Color(0xFF3B2F0B),
    secondaryContainer = Color(0xFF53451D),
    onSecondaryContainer = Color(0xFFF5E1A9),
    tertiary = Color(0xFFFFB86B),
    background = Color(0xFF141412),
    onBackground = Color(0xFFE8E2DA),
    surface = Color(0xFF1C1B19),
    onSurface = Color(0xFFE8E2DA),
    surfaceVariant = Color(0xFF4A463F),
    onSurfaceVariant = Color(0xFFCBC5BB),
    error = Color(0xFFFFB4AB),
    outline = Color(0xFF958F86)
)

@Composable
fun AnkiBackgroundTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
