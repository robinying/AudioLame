package com.robin.audiolame.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val StudioLightColors = lightColorScheme(
    primary = Color(0xFF00639B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE5FF),
    onPrimaryContainer = Color(0xFF001D32),
    secondary = Color(0xFF006B5E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF7DF5E1),
    onSecondaryContainer = Color(0xFF00201B),
    tertiary = Color(0xFFB85D00),
    onTertiary = Color.White,
    background = Color(0xFFF5F7FB),
    surface = Color(0xFFF5F7FB),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEDF1F7),
    surfaceContainerHigh = Color(0xFFE4E9F2),
    outlineVariant = Color(0xFFC8D2E0),
)

private val StudioDarkColors = darkColorScheme(
    primary = Color(0xFF66C7FF),
    onPrimary = Color(0xFF003353),
    primaryContainer = Color(0xFF143552),
    onPrimaryContainer = Color(0xFFD6ECFF),
    secondary = Color(0xFF4CDDC8),
    onSecondary = Color(0xFF003730),
    secondaryContainer = Color(0xFF123D37),
    onSecondaryContainer = Color(0xFFA7F7EA),
    tertiary = Color(0xFFFFB74D),
    onTertiary = Color(0xFF3E2200),
    background = Color(0xFF0D1117),
    surface = Color(0xFF0D1117),
    surfaceContainerLow = Color(0xFF151B24),
    surfaceContainer = Color(0xFF1B2330),
    surfaceContainerHigh = Color(0xFF232D3D),
    onSurface = Color(0xFFE6EDF6),
    onSurfaceVariant = Color(0xFF9AA8BC),
    outlineVariant = Color(0xFF2E3A4D),
)

@Composable
fun AudioLameTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) StudioDarkColors else StudioLightColors,
        content = content,
    )
}
