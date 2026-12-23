package com.jarvis.agent.service.island

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Compact control on the right edge of the nudge: a mic that toggles the
 * global microphone mute, which swaps to a rounded stop square while Marcus
 * is speaking (tap = silence). Drawn as a domed glass button with a key-light
 * gloss; while active a soft halo breathes around it.
 */
class ControlIconView(context: Context) : View(context) {

    enum class Icon { MIC, MIC_MUTED, STOP }

    var icon = Icon.MIC
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** True while actively listening/speaking → accent colour + halo. */
    var active = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val green = IslandPalette.EMERALD
    private val cyan = IslandPalette.CYAN
    private val red = IslandPalette.RED
    private var domeShader: RadialGradient? = null
    private var domeKey = 0
    private var shown = false

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        shown = isVisible
        if (isVisible) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val outer = minOf(w, h) / 2f
        val r = outer * 0.84f
        val t = SystemClock.uptimeMillis() / 1000f

        val tint = when {
            icon == Icon.STOP -> Color.rgb(250, 250, 252)
            icon == Icon.MIC_MUTED -> red
            active -> cyan
            else -> Color.WHITE
        }
        // Breathing halo while live.
        if (active || icon == Icon.STOP) {
            val breathe = 0.5f + 0.5f * sin(t * 4.2f)
            stroke.shader = null
            stroke.strokeWidth = 1.4f * density
            stroke.color = IslandPalette.withAlpha(if (icon == Icon.STOP) green else cyan, (70 + 110 * breathe).roundToInt())
            canvas.drawCircle(cx, cy, r + (outer - r) * (0.4f + 0.5f * breathe), stroke)
        }

        // Domed glass chip.
        val key = tint xor (w.toInt() shl 8)
        if (domeShader == null || domeKey != key) {
            domeKey = key
            domeShader = RadialGradient(
                cx - r * 0.3f, cy - r * 0.45f, r * 1.6f,
                intArrayOf(
                    IslandPalette.withAlpha(tint, if (icon == Icon.MIC && !active) 46 else 70),
                    IslandPalette.withAlpha(tint, 16),
                    Color.argb(40, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
            )
        }
        fill.shader = domeShader
        canvas.drawCircle(cx, cy, r, fill)
        fill.shader = null
        stroke.strokeWidth = 0.8f * density
        stroke.color = Color.argb(60, 255, 255, 255)
        canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 200f, 140f, false, stroke)

        when (icon) {
            Icon.STOP -> {
                val side = r * 0.62f
                fill.color = Color.rgb(250, 250, 252)
                canvas.drawRoundRect(
                    cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f,
                    side * 0.28f, side * 0.28f, fill
                )
            }
            Icon.MIC, Icon.MIC_MUTED -> {
                val color = when (icon) {
                    Icon.MIC_MUTED -> Color.rgb(170, 170, 180)
                    else -> if (active) Color.rgb(220, 252, 255) else Color.rgb(240, 240, 244)
                }
                val bodyW = r * 0.4f
                val bodyTop = cy - r * 0.56f
                val bodyBottom = cy + r * 0.04f
                fill.color = color
                canvas.drawRoundRect(
                    cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyBottom,
                    bodyW / 2f, bodyW / 2f, fill
                )
                stroke.color = color
                stroke.strokeWidth = 1.6f * density
                canvas.drawArc(
                    cx - r * 0.42f, cy - r * 0.22f, cx + r * 0.42f, cy + r * 0.44f,
                    0f, 180f, false, stroke
                )
                canvas.drawLine(cx, cy + r * 0.44f, cx, cy + r * 0.62f, stroke)
                if (icon == Icon.MIC_MUTED) {
                    stroke.color = red
                    stroke.strokeWidth = 1.9f * density
                    canvas.drawLine(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, stroke)
                }
            }
        }
        if (shown && (active || icon == Icon.STOP)) postInvalidateOnAnimation()
    }
}

