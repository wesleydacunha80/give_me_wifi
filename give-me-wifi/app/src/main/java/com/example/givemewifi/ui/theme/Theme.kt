package com.example.givemewifi.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val LightColors = lightColorScheme(
    primary = DeepTeal,
    onPrimary = WarmWhite,
    secondary = SkyBlue,
    onSecondary = DeepTeal,
    background = WarmWhite,
    onBackground = Slate,
    surface = WarmWhite,
    onSurface = Slate,
    surfaceVariant = Mist,
    onSurfaceVariant = DeepTeal
)

private val DarkColors = darkColorScheme(
    primary = SkyBlue,
    onPrimary = DeepTeal,
    secondary = Mist,
    onSecondary = Slate,
    background = DeepTeal,
    onBackground = WarmWhite,
    surface = DeepTeal,
    onSurface = WarmWhite,
    surfaceVariant = Slate,
    onSurfaceVariant = Mist
)

@Composable
fun GiveMeWifiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LightColors,
        typography = AppTypography,
        content = content
    )
}
