package com.jarvis.agent

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.jarvis.agent.data.MarcusThemeMode

/**
 * Clean, chat-first palette (v3.0 redesign).
 *
 * Deliberately neutral like modern AI chat apps: white / charcoal surfaces,
 * a single black-or-white primary action colour, and status colours reserved
 * for meaning only (success / warning / error). Brand warmth from the old
 * champagne theme is gone; clarity and readability come first.
 *
 * Field names are unchanged from v2 so every existing screen keeps compiling.
 */
data class MarcusPalette(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val text: Color,
    val secondaryText: Color,
    val mutedText: Color,
    /** Primary action colour: near-black in light mode, white in dark mode. */
    val accent: Color,
    val onAccent: Color,
    /** De-emphasised accent for borders/avatar rings. */
    val accentDim: Color,
    /** Soft accent used as readable secondary text / selected fills. */
    val accentSoft: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val outline: Color
)

private val MarcusDarkPalette = MarcusPalette(
    background = Color(0xFF171717),
    surface = Color(0xFF212121),
    surfaceVariant = Color(0xFF2F2F2F),
    text = Color(0xFFECECEC),
    secondaryText = Color(0xFFB4B4B4),
    mutedText = Color(0xFF8E8E8E),
    accent = Color(0xFFFFFFFF),
    onAccent = Color(0xFF111111),
    accentDim = Color(0xFFA3A3A3),
    accentSoft = Color(0xFFD4D4D4),
    success = Color(0xFF4CC38A),
    warning = Color(0xFFE8A33D),
    error = Color(0xFFF26D6D),
    outline = Color(0xFF3D3D3D)
)

private val MarcusLightPalette = MarcusPalette(
    background = Color(0xFFFFFFFF),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF4F4F4),
    text = Color(0xFF111111),
    secondaryText = Color(0xFF666666),
    mutedText = Color(0xFF8A8A8A),
    accent = Color(0xFF111111),
    onAccent = Color(0xFFFFFFFF),
    accentDim = Color(0xFF737373),
    accentSoft = Color(0xFF404040),
    success = Color(0xFF1F7A4D),
    warning = Color(0xFFB25E09),
    error = Color(0xFFD92D20),
    outline = Color(0xFFE4E4E7)
)

val LocalMarcusPalette = staticCompositionLocalOf { MarcusDarkPalette }

object MarcusColors {
    val current: MarcusPalette
        @Composable get() = LocalMarcusPalette.current
}

private val MarcusShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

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
            primaryContainer = palette.surfaceVariant,
            onPrimaryContainer = palette.text,
            secondary = palette.accentSoft,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.surfaceVariant,
            onSecondaryContainer = palette.text,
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
            primaryContainer = palette.surfaceVariant,
            onPrimaryContainer = palette.text,
            secondary = palette.accentSoft,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.surfaceVariant,
            onSecondaryContainer = palette.text,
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
            shapes = MarcusShapes,
            content = content
        )
    }
}
