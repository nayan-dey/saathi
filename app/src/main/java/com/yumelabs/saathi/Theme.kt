package com.yumelabs.saathi

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * Plato's own colours, the same on every phone. The app does not borrow the phone's wallpaper
 * colours, because the circle's colour carries meaning (see [phaseColor]) and has to stay put.
 */
private val DarkColors = darkColorScheme(
    primary = Color(0xFF9AA8FF),
    onPrimary = Color(0xFF0A1040),
    primaryContainer = Color(0xFF2B3478),
    onPrimaryContainer = Color(0xFFE0E4FF),
    secondary = Color(0xFFBFC5E6),
    onSecondary = Color(0xFF282E48),
    background = Color(0xFF0D0E12),
    onBackground = Color(0xFFECEDF1),
    surface = Color(0xFF0D0E12),
    onSurface = Color(0xFFECEDF1),
    surfaceVariant = Color(0xFF23262E),
    onSurfaceVariant = Color(0xFFA3A8B4),
    surfaceContainerLow = Color(0xFF14161B),
    surfaceContainer = Color(0xFF181B21),
    surfaceContainerHigh = Color(0xFF20242C),
    surfaceContainerHighest = Color(0xFF2A2E37),
    outline = Color(0xFF4A4F5C),
    outlineVariant = Color(0xFF2C3039),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF3D4EDB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDFE2FF),
    onPrimaryContainer = Color(0xFF0C1566),
    secondary = Color(0xFF585E7A),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF7F7FA),
    onBackground = Color(0xFF14161A),
    surface = Color(0xFFF7F7FA),
    onSurface = Color(0xFF14161A),
    surfaceVariant = Color(0xFFE4E6EC),
    onSurfaceVariant = Color(0xFF5B616E),
    surfaceContainerLow = Color(0xFFF1F2F6),
    surfaceContainer = Color(0xFFECEDF2),
    surfaceContainerHigh = Color(0xFFE5E7ED),
    surfaceContainerHighest = Color(0xFFDDDFE6),
    outline = Color(0xFF8B90A0),
    outlineVariant = Color(0xFFCDD0DA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
)

@Composable
fun PlatoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}

/** One colour per thing Plato can be doing. The floating button over other apps uses the same ones. */
fun phaseColor(phase: Phase): Color = when (phase) {
    Phase.IDLE, Phase.LISTENING -> Color(0xFF6C7CFF)
    Phase.CONNECTING -> Color(0xFF8A90A0)
    Phase.SPEAKING -> Color(0xFF22B67F)
    Phase.ACTING -> Color(0xFFF0982A)
}
