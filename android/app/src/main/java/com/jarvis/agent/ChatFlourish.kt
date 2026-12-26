package com.jarvis.agent

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Brand flourish for the chat page: one signature gradient (violet → magenta →
 * coral → amber) used sparingly — the greeting, the composer edge while Marcus
 * works, the thinking shimmer and the avatar halo. Everything else stays calm.
 */
object MarcusBrand {
    val violet = Color(0xFF8B5CF6)
    val magenta = Color(0xFFEC4899)
    val coral = Color(0xFFFB7185)
    val amber = Color(0xFFF59E0B)
    val sweep = listOf(violet, magenta, coral, amber, violet)
    val linear = listOf(violet, magenta, coral)
}

/**
 * Slow drifting aurora blobs painted behind the chat. Very low alpha so text
 * stays readable; [intensity] lifts it a little while Marcus is working.
 */
@Composable
fun AuroraBackdrop(modifier: Modifier = Modifier, dark: Boolean, intensity: Float = 1f) {
    val t = rememberInfiniteTransition(label = "aurora")
    val phase by t.animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(18000, easing = LinearEasing)),
        label = "aurora-phase"
    )
    val base = if (dark) 0.16f else 0.10f
    val a = (base * intensity).coerceIn(0f, 0.32f)
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        fun blob(color: Color, cx: Float, cy: Float, r: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = a), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = r
                ),
                radius = r,
                center = Offset(cx, cy)
            )
        }
        blob(MarcusBrand.violet, w * (0.18f + 0.10f * cos(phase)), h * (0.10f + 0.05f * sin(phase)), w * 0.75f)
        blob(MarcusBrand.magenta, w * (0.88f + 0.08f * sin(phase * 1.3f)), h * (0.22f + 0.06f * cos(phase)), w * 0.62f)
        blob(MarcusBrand.amber, w * (0.55f + 0.12f * cos(phase * 0.7f)), h * (0.98f + 0.04f * sin(phase)), w * 0.70f)
    }
}

/** Text painted with the brand gradient that slowly slides across it. */
@Composable
fun GradientText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 24.sp,
    lineHeight: TextUnit = 30.sp,
    fontWeight: FontWeight = FontWeight.SemiBold,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null
) {
    val t = rememberInfiniteTransition(label = "grad-text")
    val shift by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing), RepeatMode.Reverse),
        label = "grad-shift"
    )
    val brush = Brush.linearGradient(
        colors = MarcusBrand.linear + MarcusBrand.amber,
        start = Offset(-400f + 600f * shift, 0f),
        end = Offset(400f + 600f * shift, 80f)
    )
    Text(
        text,
        modifier = modifier,
        style = TextStyle(brush = brush, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight),
        textAlign = textAlign
    )
}

/** "Thinking" label with a light sheen sweeping across it, like premium AI apps. */
@Composable
fun ShimmerText(text: String, base: Color, modifier: Modifier = Modifier, fontSize: TextUnit = 14.sp) {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing)),
        label = "shimmer-x"
    )
    val brush = Brush.linearGradient(
        colors = listOf(base.copy(alpha = 0.45f), MarcusBrand.magenta, base, base.copy(alpha = 0.45f)),
        start = Offset(x, 0f),
        end = Offset(x + 260f, 0f)
    )
    Text(
        text,
        modifier = modifier,
        maxLines = 2,
        style = TextStyle(brush = brush, fontSize = fontSize, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    )
}

/**
 * Rotating gradient border (rounded rect). Fades in with [active]; when idle a
 * hairline outline is drawn instead by the caller.
 */
fun Modifier.gradientEdge(active: Float, corner: Dp, width: Dp = 1.6.dp): Modifier = composed {
    val t = rememberInfiniteTransition(label = "edge")
    val angle by t.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "edge-angle"
    )
    this.drawBehind {
        if (active <= 0.01f) return@drawBehind
        val stroke = width.toPx()
        val r = corner.toPx()
        val brush = Brush.sweepGradient(
            colors = MarcusBrand.sweep.map { it.copy(alpha = active) },
            center = Offset(
                size.width / 2f + size.width * 0.35f * cos(Math.toRadians(angle.toDouble())).toFloat(),
                size.height / 2f + size.height * 0.9f * sin(Math.toRadians(angle.toDouble())).toFloat()
            )
        )
        drawRoundRect(
            brush = brush,
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = stroke * 4f),
            alpha = 0.18f * active
        )
        drawRoundRect(
            brush = brush,
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = stroke)
        )
    }
}

/**
 * Avatar with a breathing brand halo; while [working] a gradient arc orbits it.
 */
@Composable
fun MarcusHaloAvatar(size: Int, working: Boolean) {
    val t = rememberInfiniteTransition(label = "halo")
    val breathe by t.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800), RepeatMode.Reverse),
        label = "halo-breathe"
    )
    val spin by t.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "halo-spin"
    )
    Box(modifier = Modifier.size((size + 10).dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(MarcusBrand.magenta.copy(alpha = 0.28f * breathe), Color.Transparent),
                    radius = r
                ),
                radius = r
            )
            if (working) {
                rotate(spin) {
                    drawArc(
                        brush = Brush.sweepGradient(listOf(Color.Transparent, MarcusBrand.violet, MarcusBrand.magenta, MarcusBrand.amber)),
                        startAngle = 0f,
                        sweepAngle = 300f,
                        useCenter = false,
                        topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
                        size = androidx.compose.ui.geometry.Size(this.size.width - 4.dp.toPx(), this.size.height - 4.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
        }
        MarcusMonogram(size = size)
    }
}

/** Brand gradient brush for primary buttons (send). */
fun brandButtonBrush(): Brush = Brush.linearGradient(MarcusBrand.linear)
