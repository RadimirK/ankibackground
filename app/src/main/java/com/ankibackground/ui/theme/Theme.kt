package com.ankibackground.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

private val LightScheme = lightColorScheme(
    primary = Color(0xFF245A49),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8EBDE),
    onPrimaryContainer = Color(0xFF12392C),
    secondary = Color(0xFF685A41),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFE4CF),
    onSecondaryContainer = Color(0xFF3D3120),
    tertiary = Color(0xFF895136),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF9E0D3),
    onTertiaryContainer = Color(0xFF482816),
    background = Color(0xFFF8F5F0),
    onBackground = Color(0xFF202923),
    surface = Color(0xFFF8F5F0),
    onSurface = Color(0xFF202923),
    surfaceVariant = Color(0xFFE9E6DC),
    onSurfaceVariant = Color(0xFF505A52),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF5F2EB),
    surfaceContainer = Color(0xFFF0EDE5),
    surfaceContainerHigh = Color(0xFFEAE7DF),
    surfaceContainerHighest = Color(0xFFE5E2D9),
    outline = Color(0xFF737E74),
    outlineVariant = Color(0xFFC9CEC3),
    error = Color(0xFF993E38)
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF9ED7B8),
    onPrimary = Color(0xFF11392A),
    primaryContainer = Color(0xFF234939),
    onPrimaryContainer = Color(0xFFD5EFDD),
    secondary = Color(0xFFD6C29C),
    onSecondary = Color(0xFF382D19),
    secondaryContainer = Color(0xFF473C2A),
    onSecondaryContainer = Color(0xFFF4E4C8),
    tertiary = Color(0xFFF0B99A),
    onTertiary = Color(0xFF4E2D1A),
    tertiaryContainer = Color(0xFF583D2F),
    onTertiaryContainer = Color(0xFFFBE2D3),
    background = Color(0xFF151B17),
    onBackground = Color(0xFFE4E9DE),
    surface = Color(0xFF151B17),
    onSurface = Color(0xFFE4E9DE),
    surfaceVariant = Color(0xFF343E35),
    onSurfaceVariant = Color(0xFFBCC7B9),
    surfaceContainerLowest = Color(0xFF101511),
    surfaceContainerLow = Color(0xFF1C221D),
    surfaceContainer = Color(0xFF222923),
    surfaceContainerHigh = Color(0xFF29312A),
    surfaceContainerHighest = Color(0xFF323A33),
    outline = Color(0xFF909E90),
    outlineVariant = Color(0xFF465347),
    error = Color(0xFFFFB4AB)
)

private val StudyTypography = Typography().let { base ->
    base.copy(
        displayMedium = base.displayMedium.copy(fontFamily = FontFamily.Serif),
        displaySmall = base.displaySmall.copy(fontFamily = FontFamily.Serif),
        headlineLarge = base.headlineLarge.copy(fontFamily = FontFamily.Serif),
        headlineMedium = base.headlineMedium.copy(fontFamily = FontFamily.Serif),
        headlineSmall = base.headlineSmall.copy(fontFamily = FontFamily.Serif)
    )
}

private val StudyShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp)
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
    MaterialTheme(colorScheme = scheme, typography = StudyTypography, shapes = StudyShapes, content = content)
}
