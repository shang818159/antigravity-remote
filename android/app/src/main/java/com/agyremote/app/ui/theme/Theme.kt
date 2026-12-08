package com.agyremote.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val AgyLightColorScheme = lightColorScheme(
    primary = AgyPrimary,
    onPrimary = Color.White,
    primaryContainer = AgyPrimarySoft,
    onPrimaryContainer = AgyPrimaryDark,
    secondary = AgyEmerald,
    onSecondary = Color.White,
    secondaryContainer = AgyEmeraldBg,
    onSecondaryContainer = AgyEmerald,
    tertiary = AgyAmber,
    onTertiary = Color.White,
    tertiaryContainer = AgyAmberBg,
    onTertiaryContainer = Color(0xFF92400E),
    background = AgyCanvas,
    onBackground = AgyTextPrimary,
    surface = AgyCardBg,
    onSurface = AgyTextPrimary,
    surfaceVariant = AgyInnerCardBg,
    onSurfaceVariant = AgyTextSecondary,
    outline = AgyBorder,
    outlineVariant = AgyBorderStrong,
    error = AgyRose,
    onError = Color.White,
    errorContainer = AgyRoseBg,
    onErrorContainer = Color(0xFF991B1B)
)

@Composable
fun AntigravityRemoteTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AgyLightColorScheme,
        typography = AgyTypography,
        content = content
    )
}
