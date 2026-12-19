package com.jarvis.agent

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Obsidian & Champagne. No emissive HUD colors or decorative glow. */
object HudColors {
    val Carbon = Color(0xFF09090B)
    val Graphite = Color(0xFF101115)
    val Recessed = Color(0xFF0B0C0F)
    val Champagne = Color(0xFFC9A86A)
    val ChampagneDim = Color(0xFF8A7147)
    val SoftBrass = Color(0xFFE5D3B3)
    val Ivory = Color(0xFFF3EFE6)
    val Ash = Color(0xFF948F86)
    val Muted = Color(0xFF5C5852)
    val Sage = Color(0xFF5B9A7E)
    val Amber = Color(0xFFD4884A)
    val Oxide = Color(0xFFB85448)
    val Hairline = Color(0xFF29262A)
    val BrassHighlight = Color(0xFFE5D3B3)
}

object MarcusFonts {
    val Editorial = FontFamily(Font(R.font.instrument_serif, FontWeight.Normal))
    val Sans = FontFamily(
        Font(R.font.geist, FontWeight.Normal),
        Font(R.font.geist, FontWeight.Medium),
        Font(R.font.geist, FontWeight.SemiBold),
        Font(R.font.geist, FontWeight.Bold)
    )
    val Mono = FontFamily(
        Font(R.font.ibm_plex_mono, FontWeight.Normal),
        Font(R.font.ibm_plex_mono_medium, FontWeight.Medium),
        Font(R.font.ibm_plex_mono_medium, FontWeight.SemiBold),
        Font(R.font.ibm_plex_mono_medium, FontWeight.Bold)
    )
}

private val MarcusBaseTypography = Typography()

val MarcusTypography = Typography(
    displayLarge = MarcusBaseTypography.displayLarge.copy(fontFamily = MarcusFonts.Editorial),
    displayMedium = MarcusBaseTypography.displayMedium.copy(fontFamily = MarcusFonts.Editorial),
    displaySmall = MarcusBaseTypography.displaySmall.copy(fontFamily = MarcusFonts.Editorial),
    headlineLarge = MarcusBaseTypography.headlineLarge.copy(fontFamily = MarcusFonts.Editorial),
    headlineMedium = MarcusBaseTypography.headlineMedium.copy(fontFamily = MarcusFonts.Editorial),
    headlineSmall = MarcusBaseTypography.headlineSmall.copy(fontFamily = MarcusFonts.Editorial),
    titleLarge = MarcusBaseTypography.titleLarge.copy(fontFamily = MarcusFonts.Sans),
    titleMedium = MarcusBaseTypography.titleMedium.copy(fontFamily = MarcusFonts.Sans),
    titleSmall = MarcusBaseTypography.titleSmall.copy(fontFamily = MarcusFonts.Sans),
    bodyLarge = MarcusBaseTypography.bodyLarge.copy(fontFamily = MarcusFonts.Sans),
    bodyMedium = MarcusBaseTypography.bodyMedium.copy(fontFamily = MarcusFonts.Sans),
    bodySmall = MarcusBaseTypography.bodySmall.copy(fontFamily = MarcusFonts.Sans),
    labelLarge = MarcusBaseTypography.labelLarge.copy(fontFamily = MarcusFonts.Sans),
    labelMedium = MarcusBaseTypography.labelMedium.copy(fontFamily = MarcusFonts.Mono),
    labelSmall = MarcusBaseTypography.labelSmall.copy(fontFamily = MarcusFonts.Mono)
)

@Composable
fun Modifier.tactileClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.985f else 1f,
        animationSpec = tween(110),
        label = "tactile-scale"
    )
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
}

@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderColor = accent ?: MarcusColors.current.outline
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MarcusColors.current.surface)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun HudButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    gold: Boolean = false,
    enabled: Boolean = true
) {
    val container = when {
        gold -> MarcusColors.current.accentSoft
        primary -> MarcusColors.current.accent
        else -> MarcusColors.current.surfaceVariant
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.985f else 1f,
        animationSpec = tween(110),
        label = "button-scale"
    )
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale },
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = if (primary || gold) MarcusColors.current.onAccent else MarcusColors.current.accentSoft,
            disabledContainerColor = MarcusColors.current.surfaceVariant,
            disabledContentColor = MarcusColors.current.mutedText
        ),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
    ) {
        Text(text, fontFamily = MarcusFonts.Sans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
    }
}

/** A quiet Marcus monogram; deliberately not a reactor or animated gaming core. */
@Composable
fun MarcusMonogram(size: Int = 42, onTap: (() -> Unit)? = null) {
    val background by animateColorAsState(
        targetValue = if (onTap == null) MarcusColors.current.surfaceVariant else MarcusColors.current.surface,
        label = "monogram"
    )
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.30f).dp))
            .background(background)
            .border(1.dp, MarcusColors.current.accentDim, RoundedCornerShape((size * 0.30f).dp))
            .then(if (onTap != null) Modifier.tactileClickable(onClick = onTap) else Modifier)
            .semantics { contentDescription = if (onTap != null) "Speak to Marcus" else "Marcus" },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "M",
            fontFamily = MarcusFonts.Editorial,
            fontSize = (size * 0.58f).sp,
            color = MarcusColors.current.accentSoft
        )
    }
}

@Composable
fun HudPermRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .tactileClickable(onClick = onGrant)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Box(modifier = Modifier.size(7.dp).background(if (granted) MarcusColors.current.success else MarcusColors.current.warning, CircleShape))
            Column(modifier = Modifier.weight(1f)) {
                Text(label, color = MarcusColors.current.text, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (granted) "Granted · tap to review" else "Not granted · tap to open settings",
                    fontFamily = MarcusFonts.Mono,
                    fontSize = 9.sp,
                    color = if (granted) MarcusColors.current.success else MarcusColors.current.warning
                )
            }
        }
        Text(
            if (granted) "REVIEW" else "GRANT",
            fontFamily = MarcusFonts.Mono,
            fontSize = 9.sp,
            letterSpacing = 0.8.sp,
            color = MarcusColors.current.accent,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
    HorizontalDivider(color = MarcusColors.current.outline)
}

@Composable
fun LedgerSectionLabel(title: String, detail: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, letterSpacing = 1.2.sp, color = MarcusColors.current.accent)
        if (detail != null) Text(detail, fontSize = 12.sp, color = MarcusColors.current.secondaryText, lineHeight = 17.sp)
    }
}

@Composable
fun MarcusFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MarcusColors.current.accent,
    unfocusedBorderColor = MarcusColors.current.outline,
    focusedTextColor = MarcusColors.current.text,
    unfocusedTextColor = MarcusColors.current.text,
    focusedLabelColor = MarcusColors.current.accent,
    unfocusedLabelColor = MarcusColors.current.secondaryText,
    cursorColor = MarcusColors.current.accent,
    focusedContainerColor = MarcusColors.current.surfaceVariant,
    unfocusedContainerColor = MarcusColors.current.surfaceVariant
)
