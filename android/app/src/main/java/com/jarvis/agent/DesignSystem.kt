package com.jarvis.agent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Marcus Design System v3 — clean AI-chat components.
 *
 * Screens use MarcusCard / MarcusPrimaryButton / MarcusSecondaryButton /
 * MarcusIconButton / StatusBanner / DeviceAccessRow. Every colour comes from
 * MarcusColors.current so light and dark mode stay consistent.
 */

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

/** Glass card: translucent surface, faint brand wash, gradient hairline, rises in. */
@Composable
fun MarcusCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = MarcusColors.current
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .riseIn()
            .clip(shape)
            .background(palette.surface.copy(alpha = 0.90f))
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(MarcusBrand.violet.copy(alpha = 0.06f), Color.Transparent),
                        endY = size.height * 0.55f
                    )
                )
            }
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        MarcusBrand.violet.copy(alpha = 0.38f),
                        palette.outline,
                        palette.outline,
                        MarcusBrand.magenta.copy(alpha = 0.28f)
                    )
                ),
                shape
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

/** Primary action: brand gradient pill with a springy press and a light haptic. */
@Composable
fun MarcusPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = MarcusColors.current
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 600f),
        label = "primary-press"
    )
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .then(
                if (enabled) Modifier.background(brandButtonBrush())
                else Modifier.background(palette.surfaceVariant)
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) Color.White else palette.mutedText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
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

/**
 * One owner for system-bar + keyboard insets on a screen root.
 *
 * Chained inset paddings consume what the previous one already applied, so the
 * bottom edge gets max(nav bar, keyboard) rather than their sum. Combined with
 * android:windowSoftInputMode="adjustResize" on MainActivity (without it Android
 * may pan the window while Compose also pads for the IME), the composer sits
 * exactly on top of the keyboard with no empty gap.
 */
fun Modifier.marcusSafeInsetPadding(): Modifier =
    systemBarsPadding().imePadding()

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

/** Marcus avatar: the user-confirmed brand mark (same logo as the launcher). Tapping it opens voice/settings when wired. */
@Composable
fun MarcusMonogram(size: Int = 38, onTap: (() -> Unit)? = null) {
    val palette = MarcusColors.current
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(palette.surfaceVariant)
            .then(if (onTap != null) Modifier.tactileClickable(onClick = onTap) else Modifier)
            .semantics { contentDescription = if (onTap != null) "Speak to Marcus" else "Marcus" },
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.marcus_logo),
            contentDescription = null,
            modifier = Modifier.size(size.dp).clip(CircleShape)
        )
    }
}

/** Permission row: tinted icon tile, live status and an Allow / On pill. */
@Composable
fun DeviceAccessRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    val palette = MarcusColors.current
    val tone by animateColorAsState(
        targetValue = if (granted) palette.success else palette.warning,
        animationSpec = tween(300),
        label = "access-tone"
    )
    val tile = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(999.dp)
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
                    .size(38.dp)
                    .clip(tile)
                    .background(tone.copy(alpha = 0.12f))
                    .border(1.dp, tone.copy(alpha = 0.30f), tile),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (granted) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                    contentDescription = if (granted) "Granted" else "Not granted",
                    tint = tone,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(label, color = palette.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    if (granted) "Active · tap to review" else "Needs access · tap to set up",
                    color = palette.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
            if (granted) {
                Row(
                    modifier = Modifier
                        .clip(pill)
                        .background(tone.copy(alpha = 0.12f))
                        .padding(start = 2.dp, end = 10.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PulseDot(color = tone, live = true, dot = 6.dp)
                    Text("On", color = tone, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Box(
                    modifier = Modifier
                        .clip(pill)
                        .background(brandButtonBrush())
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text("Allow", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        HorizontalDivider(color = palette.outline.copy(alpha = 0.6f))
    }
}

/** Shared field colours: soft grey fill, black focus ring, rounded corners handled by callers. */
@Composable
fun MarcusFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MarcusBrand.violet,
    unfocusedBorderColor = MarcusColors.current.outline,
    disabledBorderColor = MarcusColors.current.outline,
    focusedTextColor = MarcusColors.current.text,
    unfocusedTextColor = MarcusColors.current.text,
    disabledTextColor = MarcusColors.current.mutedText,
    focusedLabelColor = MarcusBrand.violet,
    unfocusedLabelColor = MarcusColors.current.secondaryText,
    cursorColor = MarcusBrand.magenta,
    focusedContainerColor = MarcusColors.current.surfaceVariant,
    unfocusedContainerColor = MarcusColors.current.surfaceVariant,
    disabledContainerColor = MarcusColors.current.surfaceVariant
)
