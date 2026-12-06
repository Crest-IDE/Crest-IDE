package com.crestide.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf

val LocalCrestColors = compositionLocalOf { DarkCrestColors }

@Composable
fun CrestTheme(
    colors: CrestColors = DarkCrestColors,
    content: @Composable () -> Unit
) {
    val colorScheme = if (colors.isDark) {
        darkColorScheme(
            primary = colors.accentPrimary,
            secondary = colors.accentGreen,
            background = colors.background,
            surface = colors.surface,
            surfaceVariant = colors.surfaceHeader,
            onPrimary = colors.textActive,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary
        )
    } else {
        lightColorScheme(
            primary = colors.accentPrimary,
            secondary = colors.accentGreen,
            background = colors.background,
            surface = colors.surface,
            surfaceVariant = colors.surfaceHeader,
            onPrimary = colors.textActive,
            onBackground = colors.textPrimary,
            onSurface = colors.textPrimary
        )
    }

    CompositionLocalProvider(LocalCrestColors provides colors) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
