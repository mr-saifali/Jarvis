package com.jarvis.agent.service.island

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Aura layers of the island, drawn in two instances:
 *
 *  - **back** (`front = false`, behind the translucent glass, expanded only):
 *    two slowly drifting nebula clouds in the mood colours plus a soft top
 *    key-light — the cinematic "space" the Marcus core floats in.
 *  - **front** (`front = true`, above the glass, compact + expanded): a
 *    rotating light-sweep rim (conic gradient) with a wide soft glow pass,
 *    and the one-shot burst ring when the panel opens.
 *
 * Canvas-only, cached shaders moved with local matrices; pauses itself when
 * hidden or detached — it never animates in the background.
 */
class AuraOrbView(context: Context, private val front: Boolean) : View(context) {

    /** Current corner radius (dp), follows the morph so the rim hugs the glass. */
    var cornerDp: Float = EXPANDED_RADIUS_DP
        set(value) {
            field = value
            invalidate()
        }

    /** Subtler rim for the compact nudge. */
    var compact: Boolean = false

    /** 1f right after expanding; decays to 0 and drives the burst ring. */
    var burst: Float = 0f

    var mood: IslandMood = IslandMood.IDLE
        set(value) {
            if (field == value) return
            field = value
            fromPrimary = primary
            fromSecondary = secondary
            blendStartMs = SystemClock.uptimeMillis()
            invalidate()
        }

    private var running = false
    private val density = resources.displayMetrics.density
    private var primary = IslandMood.IDLE.primary
    private var secondary = IslandMood.IDLE.secondary
    private var fromPrimary = primary
    private var fromSecondary = secondary
    private var blendStartMs = 0L

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val clip = Path()
    private val matrix = Matrix()
    private var nebulaA: RadialGradient? = null
    private var nebulaB: RadialGradient? = null
    private var rimShader: SweepGradient? = null
    private var keyLight: LinearGradient? = null
    private var keyLightH = 0
    private var cachedP = 0
    private var cachedS = 0

    fun startAura() {
        running = true
        invalidate()
    }

    fun stopAura() {
        running = false
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private fun updateColors() {
        val p = ((SystemClock.uptimeMillis() - blendStartMs) / 420f).coerceIn(0f, 1f)
        val e = p * p * (3f - 2f * p)
        primary = IslandPalette.lerp(fromPrimary, mood.primary, e)
        secondary = IslandPalette.lerp(fromSecondary, mood.secondary, e)
        if (primary == cachedP && secondary == cachedS && rimShader != null) return
        cachedP = primary
        cachedS = secondary
        val a = IslandPalette::withAlpha
        nebulaA = RadialGradient(0f, 0f, 1f, intArrayOf(a(primary, 120), a(primary, 36), a(primary, 0)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        nebulaB = RadialGradient(0f, 0f, 1f, intArrayOf(a(secondary, 110), a(secondary, 30), a(secondary, 0)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        rimShader = SweepGradient(
            0f, 0f,
            intArrayOf(
                a(primary, 0), a(primary, 40), a(IslandPalette.lerp(primary, Color.WHITE, 0.55f), 255),
                a(primary, 60), a(secondary, 0), a(secondary, 150), a(primary, 0)
            ),
            floatArrayOf(0f, 0.12f, 0.2f, 0.3f, 0.5f, 0.72f, 1f)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        updateColors()
        val t = SystemClock.uptimeMillis() / 1000f
        val radius = (cornerDp * density).coerceAtMost(minOf(w, h) / 2f)
        val energy = when (mood) {
            IslandMood.LISTENING -> 0.85f + 0.15f * sin(t * 5f)
            IslandMood.SPEAKING -> 0.9f + 0.1f * sin(t * 6f)
            IslandMood.THINKING -> 0.8f
            IslandMood.ERROR -> 0.75f
            IslandMood.MUTED -> 0.35f
            IslandMood.IDLE -> 0.55f + 0.1f * sin(t * 1.8f)
        }

        if (!front) {
            rect.set(0f, 0f, w, h)
            clip.reset()
            clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            // Nebula A drifts around the upper-left, B around the lower-right.
            val ra = w * 0.62f
            val ax = w * (0.3f + 0.14f * sin(t * 0.23f))
            val ay = h * (0.22f + 0.1f * cos(t * 0.31f))
            matrix.reset()
            matrix.setScale(ra, ra * 0.8f)
            matrix.postTranslate(ax, ay)
            nebulaA?.setLocalMatrix(matrix)
            fillPaint.shader = nebulaA
            fillPaint.alpha = (255 * energy).roundToInt().coerceIn(0, 255)
            canvas.drawRect(rect, fillPaint)
            val rb = w * 0.56f
            val bx = w * (0.74f + 0.12f * cos(t * 0.19f))
            val by = h * (0.62f + 0.14f * sin(t * 0.27f))
            matrix.reset()
            matrix.setScale(rb, rb * 0.9f)
            matrix.postTranslate(bx, by)
            nebulaB?.setLocalMatrix(matrix)
            fillPaint.shader = nebulaB
            fillPaint.alpha = (220 * energy).roundToInt().coerceIn(0, 255)
            canvas.drawRect(rect, fillPaint)
            // Top key-light (studio spotlight).
            if (keyLight == null || keyLightH != h.toInt()) {
                keyLightH = h.toInt()
                keyLight = LinearGradient(0f, 0f, 0f, h * 0.45f,
                    Color.argb(26, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
            }
            fillPaint.shader = keyLight
            fillPaint.alpha = 255
            canvas.drawRect(rect, fillPaint)
            fillPaint.shader = null
            canvas.restore()
        } else {
            val speed = when (mood) {
                IslandMood.THINKING -> 210f
                IslandMood.LISTENING, IslandMood.SPEAKING -> 150f
                IslandMood.MUTED -> 30f
                else -> 70f
            }
            matrix.reset()
            matrix.setRotate((t * speed) % 360f)
            matrix.postTranslate(w / 2f, h / 2f)
            rimShader?.setLocalMatrix(matrix)
            strokePaint.shader = rimShader
            val rimEnergy = if (compact) energy * 0.75f else energy
            // Wide soft glow pass, then the crisp rim.
            val glowW = (if (compact) 3f else 5f) * density
            strokePaint.strokeWidth = glowW
            strokePaint.alpha = (90 * rimEnergy).roundToInt().coerceIn(0, 255)
            rect.set(glowW / 2f, glowW / 2f, w - glowW / 2f, h - glowW / 2f)
            canvas.drawRoundRect(rect, radius - glowW / 2f, radius - glowW / 2f, strokePaint)
            val rimW = (if (compact) 1.1f else 1.4f) * density
            strokePaint.strokeWidth = rimW
            strokePaint.alpha = (255 * rimEnergy).roundToInt().coerceIn(0, 255)
            rect.set(rimW / 2f, rimW / 2f, w - rimW / 2f, h - rimW / 2f)
            canvas.drawRoundRect(rect, radius - rimW / 2f, radius - rimW / 2f, strokePaint)
            strokePaint.shader = null
            strokePaint.alpha = 255

            // One-shot burst ring right after the panel opens.
            if (burst > 0.01f) {
                burst = (burst - 0.02f).coerceAtLeast(0f)
                val grow = (1f - burst) * 6f * density
                val inset = (1f * density + grow)
                rect.set(inset, inset, w - inset, h - inset)
                strokePaint.strokeWidth = (2.6f * burst + 0.4f) * density
                strokePaint.color = IslandPalette.withAlpha(IslandPalette.lerp(primary, Color.WHITE, 0.4f), (200 * burst).roundToInt())
                canvas.drawRoundRect(rect, (radius - grow).coerceAtLeast(0f), (radius - grow).coerceAtLeast(0f), strokePaint)
            }
        }
        if (running && visibility == View.VISIBLE) postInvalidateOnAnimation()
    }
}
