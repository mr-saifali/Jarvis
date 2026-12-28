package com.jarvis.agent

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Calendar

/**
 * "Living" settings kit (v3.18): pulse dots, spring switch, sliding segmented
 * control, gradient tab bar, readiness ring and the hero status card. Every
 * colour still comes from MarcusColors / MarcusBrand so light + dark match.
 */

/** Soft rise + fade the first time a block appears. */
fun Modifier.riseIn(delayMs: Int = 0): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (delayMs > 0) delay(delayMs.toLong())
        progress.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 240f))
    }
    this.graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * 18.dp.toPx()
        val s = 0.975f + 0.025f * p
        scaleX = s
        scaleY = s
    }
}

/** Status dot; when [live] a ring keeps radiating out of it. */
@Composable
fun PulseDot(color: Color, live: Boolean, modifier: Modifier = Modifier, dot: Dp = 8.dp) {
    val t = rememberInfiniteTransition(label = "pulse")
    val p by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1700, easing = LinearEasing)),
        label = "pulse-p"
    )
    Box(modifier = modifier.size(dot * 2.2f), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = dot.toPx() / 2f
            if (live) {
                drawCircle(color = color.copy(alpha = 0.40f * (1f - p)), radius = r + r * 1.2f * p)
            }
            drawCircle(color = color, radius = r)
        }
    }
}

/** Spring switch: gradient track, white thumb that stretches while pressed. */
@Composable
fun LivingSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val palette = MarcusColors.current
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pos by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
        label = "switch-pos"
    )
    val stretch by animateFloatAsState(
        targetValue = if (pressed && enabled) 1f else 0f,
        animationSpec = tween(120),
        label = "switch-stretch"
    )
    val trackW = 52.dp
    val thumbW = 26.dp + 6.dp * stretch
    Box(
        modifier = Modifier
            .size(width = trackW, height = 32.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(palette.surfaceVariant)
            .drawBehind {
                drawRect(brush = Brush.linearGradient(MarcusBrand.linear), alpha = pos.coerceIn(0f, 1f))
            }
            .border(1.dp, palette.outline.copy(alpha = (1f - pos).coerceIn(0f, 1f)), CircleShape)
            .toggleable(
                value = checked,
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(it)
                }
            )
            .padding(3.dp)
    ) {
        Box(
            modifier = Modifier
                .offset(x = (trackW - 6.dp - thumbW) * pos)
                .size(width = thumbW, height = 26.dp)
                .shadow(3.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

/** Pill segmented control whose highlight glides between options. */
@Composable
fun <T> SlidingSegmented(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    icon: (T) -> ImageVector,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = MarcusColors.current
    val haptics = LocalHapticFeedback.current
    val index = options.indexOf(selected).coerceAtLeast(0)
    val pill = RoundedCornerShape(999.dp)
    BoxWithConstraints(
        modifier = modifier
            .clip(pill)
            .background(palette.surfaceVariant.copy(alpha = 0.85f))
            .border(1.dp, palette.outline.copy(alpha = 0.7f), pill)
            .padding(3.dp)
    ) {
        val segW = maxWidth / options.size
        val x by animateDpAsState(
            targetValue = segW * index,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 380f),
            label = "seg-x"
        )
        Box(
            modifier = Modifier
                .offset(x = x)
                .width(segW)
                .height(36.dp)
                .shadow(4.dp, pill)
                .clip(pill)
                .background(palette.surface)
                .border(1.dp, Brush.linearGradient(MarcusBrand.linear.map { it.copy(alpha = 0.75f) }), pill)
        )
        Row(modifier = Modifier.fillMaxWidth().height(36.dp)) {
            options.forEach { option ->
                val active = option == selected
                val tint by animateColorAsState(
                    targetValue = if (active) palette.text else palette.secondaryText,
                    animationSpec = tween(220),
                    label = "seg-tint"
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pill)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!active) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(option)
                            }
                        },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(icon(option), contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        label(option),
                        color = tint,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** Settings sections as glowing pills; the active one fills with the brand gradient. */
@Composable
internal fun LivingTabBar(selected: MarcusSettingsPage, onSelect: (MarcusSettingsPage) -> Unit) {
    val palette = MarcusColors.current
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MarcusSettingsPage.values().forEach { page ->
            val active = page == selected
            val glow by animateFloatAsState(
                targetValue = if (active) 1f else 0f,
                animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f),
                label = "tab-glow-${page.name}"
            )
            val iconScale by animateFloatAsState(
                targetValue = if (active) 1.18f else 1f,
                animationSpec = spring(dampingRatio = 0.42f, stiffness = 520f),
                label = "tab-icon-${page.name}"
            )
            val fg by animateColorAsState(
                targetValue = if (active) Color.White else palette.secondaryText,
                animationSpec = tween(220),
                label = "tab-fg-${page.name}"
            )
            val pill = RoundedCornerShape(999.dp)
            Row(
                modifier = Modifier
                    .clip(pill)
                    .background(palette.surface.copy(alpha = 0.72f))
                    .drawBehind {
                        drawRect(brush = Brush.linearGradient(MarcusBrand.linear), alpha = glow.coerceIn(0f, 1f))
                    }
                    .border(1.dp, palette.outline.copy(alpha = (1f - glow).coerceIn(0f, 1f)), pill)
                    .tactileClickable {
                        if (!active) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(page)
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(
                    imageVector = page.icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { scaleX = iconScale; scaleY = iconScale }
                )
                Text(
                    page.label,
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

/** Small "Island on" style chip with a live pulse. */
@Composable
fun LiveChip(label: String, on: Boolean) {
    val palette = MarcusColors.current
    val c by animateColorAsState(
        targetValue = if (on) palette.success else palette.warning,
        animationSpec = tween(300),
        label = "chip-$label"
    )
    val pill = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(pill)
            .background(c.copy(alpha = 0.10f))
            .border(1.dp, c.copy(alpha = 0.30f), pill)
            .padding(start = 4.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulseDot(color = c, live = on, dot = 6.dp)
        Text(label, color = palette.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(if (on) " on" else " off", color = c, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** Ring that sweeps up to [ready]/[total] with the brand gradient. */
@Composable
fun ReadinessRing(ready: Int, total: Int, modifier: Modifier = Modifier) {
    val palette = MarcusColors.current
    val target = if (total <= 0) 0f else ready.toFloat() / total
    val progress = remember { Animatable(0f) }
    LaunchedEffect(target) {
        progress.animateTo(target, spring(dampingRatio = 0.7f, stiffness = 120f))
    }
    Box(modifier = modifier.size(50.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2f
            val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            drawArc(
                color = palette.outline,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke)
            )
            drawArc(
                brush = Brush.sweepGradient(MarcusBrand.sweep),
                startAngle = -90f,
                sweepAngle = 360f * progress.value.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$ready/$total", color = palette.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 15.sp)
            Text("ready", color = palette.mutedText, fontSize = 9.sp, lineHeight = 11.sp)
        }
    }
}

private fun timeGreeting(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        in 17..21 -> "Good evening"
        else -> "Up late"
    }
}

/** Hero card at the top of Settings: avatar halo, name, live system chips. */
@Composable
internal fun SettingsHero(
    name: String,
    title: String,
    working: Boolean,
    islandOn: Boolean,
    micOn: Boolean,
    wakeOn: Boolean,
    brainOn: Boolean
) {
    val palette = MarcusColors.current
    val shape = RoundedCornerShape(24.dp)
    val ready = listOf(islandOn, micOn, wakeOn, brainOn).count { it }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .riseIn()
            .gradientEdge(active = 0.6f, corner = 24.dp)
            .clip(shape)
            .background(palette.surface.copy(alpha = 0.80f))
            .drawBehind {
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(MarcusBrand.magenta.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(size.width, 0f),
                        radius = size.width * 0.6f
                    ),
                    radius = size.width * 0.6f,
                    center = Offset(size.width, 0f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(MarcusBrand.violet.copy(alpha = 0.14f), Color.Transparent),
                        center = Offset(0f, size.height),
                        radius = size.width * 0.5f
                    ),
                    radius = size.width * 0.5f,
                    center = Offset(0f, size.height)
                )
            }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MarcusHaloAvatar(size = 44, working = working)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(timeGreeting(), color = palette.secondaryText, fontSize = 12.sp)
                Text(
                    name.ifBlank { "Operator" },
                    color = palette.text,
                    fontSize = 18.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    title.ifBlank { "Personal assistant" },
                    color = palette.mutedText,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ReadinessRing(ready = ready, total = 4)
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiveChip("Island", islandOn)
            LiveChip("Mic", micOn)
            LiveChip("Wake", wakeOn)
            LiveChip("Brain", brainOn)
        }
    }
}
