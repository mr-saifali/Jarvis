package com.jarvis.agent.service.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.jarvis.agent.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Marcus companion for the expanded island — a calm anime girl portrait with
 * soft, quiet motion (never loud):
 *
 *  - entrance: gentle pop-in with a few sparkles,
 *  - idle: slow float + breathing, natural blinks every few seconds,
 *  - listening: tiny head tilt and soft ripples that follow your voice,
 *  - thinking: three dots drifting beside her,
 *  - speaking: light bob in time with her voice,
 *  - [cheer]: a short happy smile (eyes closed) when an answer lands.
 *
 * A few faint sakura petals drift in the background. Pure presentation.
 */
class AnimeCompanionView(context: Context) : View(context) {

    var mood: IslandMood
        get() = blend.target
        set(value) {
            blend.set(value)
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val blend = MoodBlend(IslandMood.IDLE)
    private val voice = VoiceLevel()
    private val startMs = SystemClock.uptimeMillis()
    private var running = false

    private val face: Bitmap? = runCatching { BitmapFactory.decodeResource(resources, R.drawable.marcus_companion) }.getOrNull()
    private val faceBlink: Bitmap? = runCatching { BitmapFactory.decodeResource(resources, R.drawable.marcus_companion_blink) }.getOrNull()

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val clip = Path()
    private val dst = RectF()

    private var nextBlinkMs = SystemClock.uptimeMillis() + 2200
    private var blinkUntilMs = 0L
    private var doubleBlinkAt = 0L
    private var cheerUntilMs = 0L
    private var entranceStartMs = -1L

    private data class Petal(var x: Float, var y: Float, val speed: Float, val sway: Float, val size: Float, val phase: Float)
    private val petals = List(5) {
        Petal(Random.nextFloat(), Random.nextFloat(), 0.025f + Random.nextFloat() * 0.03f,
            0.04f + Random.nextFloat() * 0.05f, 2.2f + Random.nextFloat() * 1.6f, Random.nextFloat() * 6.28f)
    }
    private var lastFrameMs = SystemClock.uptimeMillis()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun pushVoiceLevel(rmsdB: Float) = voice.push(rmsdB)

    /** Replays the soft pop-in (called when the expanded panel opens). */
    fun playEntrance() {
        entranceStartMs = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Short happy expression, e.g. when an answer arrives. */
    fun cheer() {
        cheerUntilMs = SystemClock.uptimeMillis() + 1100
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        running = isVisible
        if (isVisible) { lastFrameMs = SystemClock.uptimeMillis(); invalidate() }
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private fun easeOutBack(x: Float, s: Float = 1.6f): Float {
        val c = s + 1f
        val y = x - 1f
        return 1f + c * y * y * y + s * y * y
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = SystemClock.uptimeMillis()
        val t = (now - startMs) / 1000f
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0f, 0.05f)
        lastFrameMs = now
        blend.update()
        val m = blend.target
        voice.tick(t, m)
        val p = blend.primary
        val s = blend.secondary
        val v = voice.level

        val cx = w / 2f
        val baseR = min(w, h) * 0.33f

        // Entrance: 0.6 → 1 with a soft overshoot, fade in.
        var enter = 1f
        if (entranceStartMs > 0) {
            val e = ((now - entranceStartMs) / 620f).coerceIn(0f, 1f)
            enter = e
            if (e >= 1f) entranceStartMs = -1L
        }
        val enterScale = if (enter < 1f) 0.6f + 0.4f * easeOutBack(enter) else 1f
        val alpha = (255 * min(1f, enter * 1.6f)).toInt()

        // Calm motion per mood.
        val bobAmp = when (m) {
            IslandMood.SPEAKING -> 1.6f + 2.2f * v
            IslandMood.LISTENING -> 1.4f
            else -> 2f
        } * density
        val bob = sin(t * 2f * PI.toFloat() / 3.2f) * bobAmp
        val breathe = 1f + 0.012f * sin(t * 2f * PI.toFloat() / 4f) + if (m == IslandMood.SPEAKING) 0.02f * v else 0f
        val tilt = when (m) {
            IslandMood.LISTENING -> 3f * sin(t * 1.1f)
            IslandMood.THINKING -> -4f + 1.5f * sin(t * 0.9f)
            else -> 1.2f * sin(t * 0.6f)
        }
        val r = baseR * breathe * enterScale
        val cy = h / 2f + bob

        // Faint sakura petals drifting behind.
        for (pt in petals) {
            pt.y += pt.speed * dt
            if (pt.y > 1.1f) { pt.y = -0.1f; pt.x = Random.nextFloat() }
            val px = (pt.x + sin(t * 0.8f + pt.phase) * pt.sway) * w
            val py = pt.y * h
            fill.color = Color.argb((60 * (alpha / 255f)).toInt(), 255, 183, 213)
            canvas.save()
            canvas.rotate(t * 40f + pt.phase * 57f, px, py)
            dst.set(px - pt.size * density, py - pt.size * 0.6f * density, px + pt.size * density, py + pt.size * 0.6f * density)
            canvas.drawOval(dst, fill)
            canvas.restore()
        }

        // Soft halo.
        fill.shader = null
        for (i in 3 downTo 1) {
            fill.color = IslandPalette.withAlpha(p, ((14 + if (m == IslandMood.LISTENING) 18 * v else 0f) * (alpha / 255f) / i).toInt())
            canvas.drawCircle(cx, cy, r + i * 5f * density, fill)
        }

        // Listening ripples follow the voice.
        if (m == IslandMood.LISTENING) {
            for (k in 0 until 2) {
                val ph = ((t * 0.7f + k * 0.5f) % 1f)
                stroke.strokeWidth = 1.2f * density
                stroke.color = IslandPalette.withAlpha(p, ((1f - ph) * (50 + 120 * v) * (alpha / 255f)).toInt())
                canvas.drawCircle(cx, cy, r + (4f + ph * 14f) * density, stroke)
            }
        }

        // Portrait, clipped to a circle, with tilt.
        val bmp = when {
            now < cheerUntilMs -> faceBlink ?: face
            now < blinkUntilMs -> faceBlink ?: face
            else -> face
        }
        if (now >= nextBlinkMs && now >= cheerUntilMs) {
            blinkUntilMs = now + 130
            if (doubleBlinkAt == 0L && Random.nextFloat() < 0.25f) {
                doubleBlinkAt = now + 300
                nextBlinkMs = doubleBlinkAt
            } else {
                doubleBlinkAt = 0L
                nextBlinkMs = now + 2600 + Random.nextLong(2900)
            }
        }
        canvas.save()
        canvas.rotate(tilt, cx, cy)
        fill.color = Color.rgb(16, 18, 28)
        fill.alpha = alpha
        canvas.drawCircle(cx, cy, r, fill)
        if (bmp != null) {
            clip.reset()
            clip.addCircle(cx, cy, r, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            val side = r * 2.08f
            dst.set(cx - side / 2f, cy - side / 2f + r * 0.06f, cx + side / 2f, cy + side / 2f + r * 0.06f)
            bmpPaint.alpha = alpha
            canvas.drawBitmap(bmp, null, dst, bmpPaint)
            canvas.restore()
        }
        // Thin glass rim.
        stroke.strokeWidth = 1.4f * density
        stroke.color = IslandPalette.withAlpha(IslandPalette.lerp(p, Color.WHITE, 0.45f), (170 * (alpha / 255f)).toInt())
        canvas.drawCircle(cx, cy, r, stroke)
        canvas.restore()

        // Thinking: three dots drifting beside her.
        if (m == IslandMood.THINKING) {
            for (k in 0 until 3) {
                val a = 0.55f + 0.45f * sin(t * 4f - k * 0.9f)
                fill.color = IslandPalette.withAlpha(IslandPalette.lerp(p, Color.WHITE, 0.3f), (220 * a * (alpha / 255f)).toInt())
                canvas.drawCircle(cx + r + (6f + k * 6f) * density, cy - r * 0.55f - k * 3f * density, (1.6f + 0.6f * a) * density, fill)
            }
        }

        // Entrance / cheer sparkles.
        val sparkle = when {
            entranceStartMs > 0 -> 1f - ((now - entranceStartMs) / 620f).coerceIn(0f, 1f)
            now < cheerUntilMs -> ((cheerUntilMs - now) / 1100f).coerceIn(0f, 1f)
            else -> 0f
        }
        if (sparkle > 0.01f) {
            stroke.strokeWidth = 1.2f * density
            for (k in 0 until 4) {
                val ang = (k * 90f + 45f + t * 30f) * PI.toFloat() / 180f
                val dist = r + (6f + (1f - sparkle) * 10f) * density
                val sx = cx + cos(ang) * dist
                val sy = cy + sin(ang) * dist
                val len = 3.2f * density * sparkle
                stroke.color = Color.argb((230 * sparkle).toInt(), 255, 255, 255)
                canvas.drawLine(sx - len, sy, sx + len, sy, stroke)
                canvas.drawLine(sx, sy - len, sx, sy + len, stroke)
            }
        }
        // Subtle secondary-colour glint on the rim.
        val ga = (t * 0.35f) % 1f * 2f * PI.toFloat()
        fill.color = IslandPalette.withAlpha(s, (90 * (alpha / 255f)).toInt())
        canvas.drawCircle(cx + cos(ga) * r, cy + sin(ga) * r, max(1.4f * density, 1f), fill)

        if (running) postInvalidateOnAnimation()
    }
}
