package com.jarvis.agent

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.jarvis.agent.data.MarcusThemeMode

/** Colors used by the chat-first Marcus UI. Legacy screens retain their original palette. */
data class MarcusPalette(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val text: Color,
    val secondaryText: Color,
    val mutedText: Color,
    val accent: Color,
    val onAccent: Color,
    val accentDim: Color,
    val accentSoft: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val outline: Color
)

private val MarcusDarkPalette = MarcusPalette(
    background = Color(0xFF09090B),
    surface = Color(0xFF101115),
    surfaceVariant = Color(0xFF0B0C0F),
    text = Color(0xFFF3EFE6),
    secondaryText = Color(0xFF948F86),
    mutedText = Color(0xFF858079),
    accent = Color(0xFFC9A86A),
    onAccent = Color(0xFF09090B),
    accentDim = Color(0xFF8A7147),
    accentSoft = Color(0xFFE5D3B3),
    success = Color(0xFF5B9A7E),
    warning = Color(0xFFD4884A),
    error = Color(0xFFD97567),
    outline = Color(0xFF29262A)
)

private val MarcusLightPalette = MarcusPalette(
    background = Color(0xFFF7F7F5),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF0F0ED),
    text = Color(0xFF202124),
    secondaryText = Color(0xFF62666D),
    mutedText = Color(0xFF68676B),
    accent = Color(0xFF805B18),
    onAccent = Color(0xFFFFFFFF),
    accentDim = Color(0xFFB49A67),
    accentSoft = Color(0xFF705214),
    success = Color(0xFF27745A),
    warning = Color(0xFF9A5B16),
    error = Color(0xFFB3261E),
    outline = Color(0xFFD9DAD6)
)

val LocalMarcusPalette = staticCompositionLocalOf { MarcusDarkPalette }

object MarcusColors {
    val current: MarcusPalette
        @Composable get() = LocalMarcusPalette.current
}

@Composable
fun MarcusTheme(mode: MarcusThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        MarcusThemeMode.SYSTEM -> isSystemInDarkTheme()
        MarcusThemeMode.LIGHT -> false
        MarcusThemeMode.DARK -> true
    }
    val palette = if (dark) MarcusDarkPalette else MarcusLightPalette
    val scheme = if (dark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.accentSoft,
            onSecondary = palette.onAccent,
            background = palette.background,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.secondaryText,
            outline = palette.outline,
            error = palette.error,
            onError = Color.White
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            secondary = palette.accentSoft,
            onSecondary = palette.onAccent,
            background = palette.background,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.secondaryText,
            outline = palette.outline,
            error = palette.error,
            onError = Color.White
        )
    }
    CompositionLocalProvider(LocalMarcusPalette provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            typography = MarcusTypography,
            content = content
        )
    }
}
