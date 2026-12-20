package com.jarvis.agent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Marcus Design System v3 — clean AI-chat components.
 *
 * New code should use MarcusCard / MarcusPrimaryButton / MarcusSecondaryButton /
 * MarcusIconButton / MarcusInput / StatusBanner / SectionHeader. The Hud*
 * names are kept only as compatibility shims for screens that have not been
 * migrated yet (assistant setup, quick panel, settings pages).
 */

/**
 * Legacy palette constants kept for not-yet-migrated surfaces.
 * New code must use MarcusColors.current instead of these fixed colours.
 */
@Deprecated("Use MarcusColors.current — fixed colours cannot adapt to light mode.")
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

/** One sans family, readable sizes. No tiny mono labels anywhere in the new UI. */
val MarcusTypography = Typography(
    displayLarge = MarcusBaseTypography.displayLarge.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 30.sp, lineHeight = 37.sp, fontWeight = FontWeight.SemiBold
    ),
    displayMedium = MarcusBaseTypography.displayMedium.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 26.sp, lineHeight = 33.sp, fontWeight = FontWeight.SemiBold
    ),
    displaySmall = MarcusBaseTypography.displaySmall.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold
    ),
    headlineLarge = MarcusBaseTypography.headlineLarge.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold
    ),
    headlineMedium = MarcusBaseTypography.headlineMedium.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold
    ),
    headlineSmall = MarcusBaseTypography.headlineSmall.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold
    ),
    titleLarge = MarcusBaseTypography.titleLarge.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold
    ),
    titleMedium = MarcusBaseTypography.titleMedium.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold
    ),
    titleSmall = MarcusBaseTypography.titleSmall.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = MarcusBaseTypography.bodyLarge.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 16.sp, lineHeight = 24.sp
    ),
    bodyMedium = MarcusBaseTypography.bodyMedium.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 14.sp, lineHeight = 21.sp
    ),
    bodySmall = MarcusBaseTypography.bodySmall.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 13.sp, lineHeight = 19.sp
    ),
    labelLarge = MarcusBaseTypography.labelLarge.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold
    ),
    labelMedium = MarcusBaseTypography.labelMedium.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium
    ),
    labelSmall = MarcusBaseTypography.labelSmall.copy(
        fontFamily = MarcusFonts.Sans, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium
    )
)

/** Subtle press scale, with the standard Material ripple kept on top. */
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

/** Clean elevated card: white/charcoal surface, 1dp outline, generous radius. */
@Composable
fun MarcusCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = MarcusColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .border(1.dp, palette.outline, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

/** Compatibility shim for the old card name. */
@Composable
fun HudGlassCard(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = MarcusColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .border(1.dp, accent ?: palette.outline, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

/** Filled primary button (black in light mode, white in dark mode). */
@Composable
fun MarcusPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = MarcusColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.accent,
            contentColor = palette.onAccent,
            disabledContainerColor = palette.surfaceVariant,
            disabledContentColor = palette.mutedText
        ),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Quiet secondary button on a soft grey fill. */
@Composable
fun MarcusSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = MarcusColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = palette.surfaceVariant,
            contentColor = palette.text,
            disabledContainerColor = palette.surfaceVariant,
            disabledContentColor = palette.mutedText
        ),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Compatibility shim: old `primary`/`gold` both map to the clean primary style.
 * New code should call MarcusPrimaryButton / MarcusSecondaryButton directly.
 */
@Composable
fun MarcusButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    gold: Boolean = false,
    enabled: Boolean = true
) {
    if (primary || gold) {
        MarcusPrimaryButton(text = text, onClick = onClick, modifier = modifier, enabled = enabled)
    } else {
        MarcusSecondaryButton(text = text, onClick = onClick, modifier = modifier, enabled = enabled)
    }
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
    MarcusButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        primary = primary,
        gold = gold,
        enabled = enabled
    )
}

/**
 * Circular icon button with an accessible label. When [selected] is true the
 * button fills with the primary colour (used for the Terminal mode toggle).
 */
@Composable
fun MarcusIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    tint: Color? = null
) {
    val palette = MarcusColors.current
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (selected) palette.accent else Color.Transparent)
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: if (selected) palette.onAccent else palette.text,
            modifier = Modifier.size(22.dp)
        )
    }
}

/** Standard rounded text input used across settings forms. */
@Composable
fun MarcusInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    label: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 5,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        placeholder = if (placeholder != null) {
            { Text(placeholder) }
        } else {
            null
        },
        label = if (label != null) {
            { Text(label) }
        } else {
            null
        },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = if (singleLine) 1 else maxLines,
        shape = RoundedCornerShape(14.dp),
        colors = MarcusFieldColors(),
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions
    )
}

/** Inline notice with an icon and optional dismiss action. Errors tint red. */
@Composable
fun StatusBanner(
    text: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    onDismiss: (() -> Unit)? = null
) {
    if (text.isBlank()) return
    val palette = MarcusColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isError) palette.error.copy(alpha = 0.10f) else palette.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isError) Icons.Filled.Warning else Icons.Filled.Info,
                contentDescription = null,
                tint = if (isError) palette.error else palette.secondaryText,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text,
                modifier = Modifier.weight(1f),
                color = if (isError) palette.error else palette.text,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss",
                        tint = palette.secondaryText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

/** Small coloured dot used next to status text (online, setup needed, …). */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
    )
}

/** Plain-language section heading for settings screens. */
@Composable
fun SectionHeader(
    title: String,
    detail: String? = null,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            color = MarcusColors.current.text,
            fontSize = 16.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (detail != null) {
            Text(
                detail,
                color = MarcusColors.current.secondaryText,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        }
    }
}

@Composable
fun LedgerSectionLabel(title: String, detail: String? = null) {
    SectionHeader(title = title, detail = detail)
}

/** Quiet circular Marcus avatar. Tapping it opens voice/settings when wired. */
@Composable
fun MarcusMonogram(size: Int = 38, onTap: (() -> Unit)? = null) {
    val palette = MarcusColors.current
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(palette.accent)
            .then(if (onTap != null) Modifier.tactileClickable(onClick = onTap) else Modifier)
            .semantics { contentDescription = if (onTap != null) "Speak to Marcus" else "Marcus" },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "M",
            color = palette.onAccent,
            fontFamily = MarcusFonts.Sans,
            fontWeight = FontWeight.Bold,
            fontSize = (size * 0.48f).sp
        )
    }
}

/** Permission row: status icon, plain title/subtitle and a clear action label. */
@Composable
fun DeviceAccessRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    val palette = MarcusColors.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .tactileClickable(onClick = onGrant)
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                    contentDescription = if (granted) "Granted" else "Not granted",
                    tint = if (granted) palette.success else palette.warning,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(label, color = palette.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (granted) "Granted — tap to review in Android settings" else "Not granted — tap to set up",
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
            Text(
                if (granted) "Review" else "Set up",
                color = palette.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        HorizontalDivider(color = palette.outline)
    }
}

@Composable
fun HudPermRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    DeviceAccessRow(label = label, granted = granted, onGrant = onGrant)
}

@Composable
fun MarcusGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = MarcusColors.current
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(text, color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Shared field colours: soft grey fill, black focus ring, rounded corners handled by callers. */
@Composable
fun MarcusFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MarcusColors.current.text,
    unfocusedBorderColor = MarcusColors.current.outline,
    disabledBorderColor = MarcusColors.current.outline,
    focusedTextColor = MarcusColors.current.text,
    unfocusedTextColor = MarcusColors.current.text,
    disabledTextColor = MarcusColors.current.mutedText,
    focusedLabelColor = MarcusColors.current.text,
    unfocusedLabelColor = MarcusColors.current.secondaryText,
    cursorColor = MarcusColors.current.text,
    focusedContainerColor = MarcusColors.current.surfaceVariant,
    unfocusedContainerColor = MarcusColors.current.surfaceVariant,
    disabledContainerColor = MarcusColors.current.surfaceVariant
)
