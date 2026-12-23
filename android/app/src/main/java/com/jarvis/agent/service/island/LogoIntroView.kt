package com.jarvis.agent.service.island

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import com.jarvis.agent.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Cinematic Marcus logo intro, played once each time the resting point opens
 * into the nudge (tap or wake word). Pure presentation, ~1.2 s:
 *
 *  1. Ignition — a white-hot flare with an anamorphic lens streak tears across
 *     the glass and a shockwave ring rolls outward.
 *  2. Title card — the Marcus emblem drops in from big and rotated, with
 *     motion-blur ghosts, settles, and a light sweep glints across the metal.
 *  3. Hand-off — the emblem flies to the mini core on the left of the nudge and
 *     dissolves into it, then the label and controls appear (the service
 *     staggers those reveals to match [LANDING_MS]).
 *
 * Never touches window geometry; draws over the capsule and hides itself
 * when the sequence ends or is cancelled.
 */
class LogoIntroView(context: Context) : View(context) {

    companion object {
        const val DURATION_MS = 1500L
        /** When the emblem reaches the mini core — reveal the nudge content from here. */
        const val LANDING_MS = 1125L
    }

    /** Where the emblem should land (centre of the mini core), in this view's coordinates. */
    var landingPoint: (() -> PointF?)? = null

    var mood: IslandMood = IslandMood.IDLE

    private val density = resources.displayMetrics.density
    private val emblem: Bitmap? = runCatching {
        BitmapFactory.decodeResource(resources, R.drawable.marcus_emblem)
    }.getOrNull()

    private var t = -1f
    private var animator: ValueAnimator? = null

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val flarePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dst = RectF()

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val isPlaying: Boolean get() = t >= 0f

    fun play() {
        if (emblem == null) return
        animator?.cancel()
        visibility = VISIBLE
        t = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                t = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true; finish() }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) finish() }
            })
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        finish()
    }

    private fun finish() {
        t = -1f
        visibility = GONE
        invalidate()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    // --------------------------------------------------------------- easing

    private fun seg(x: Float, a: Float, b: Float) = ((x - a) / (b - a)).coerceIn(0f, 1f)
    private fun easeOutCubic(x: Float) = 1f - (1f - x).pow(3)
    private fun easeInOutCubic(x: Float) =
        if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f
    private fun easeOutBack(x: Float, s: Float = 1.9f): Float {
        val c3 = s + 1f
        return 1f + c3 * (x - 1f).pow(3) + s * (x - 1f).pow(2)
    }
    /** 0 → 1 → 0 bump between a and c, peaking at b. */
    private fun bell(x: Float, a: Float, b: Float, c: Float): Float = when {
        x <= a || x >= c -> 0f
        x < b -> easeOutCubic((x - a) / (b - a))
        else -> 1f - easeInOutCubic((x - b) / (c - b))
    }
    private fun lerp(a: Float, b: Float, f: Float) = a + (b - a) * f

    // ---------------------------------------------------------------- draw

    override fun onDraw(canvas: Canvas) {
        val bmp = emblem ?: return
        if (t < 0f) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val p = mood.primary
        val s = mood.secondary

        // 0 — charge-up: sparks spiral in from a wide ring and collapse into the
        // camera point just before ignition, like the island drawing power.
        val charge = seg(t, 0f, 0.12f)
        if (charge < 1f) {
            val inv = 1f - easeOutCubic(charge)
            for (i in 0 until 14) {
                val a = (i / 14f) * 6.2832f + charge * 2.6f
                val rr = lerp(4f * density, w * 0.42f, inv)
                val px = cx + kotlin.math.cos(a) * rr
                val py = cy + kotlin.math.sin(a) * rr * 0.45f
                sparklePaint.color = IslandPalette.withAlpha(if (i % 2 == 0) p else s, (230 * (0.3f + 0.7f * charge)).toInt())
                sparklePaint.strokeWidth = (1.2f + 1.6f * charge) * density
                val tail = 6f * density * inv
                canvas.drawLine(px, py, px + kotlin.math.cos(a + 1.57f) * tail, py + kotlin.math.sin(a + 1.57f) * tail * 0.45f, sparklePaint)
            }
        }

        // 1 — ignition flare at centre.
        val flare = bell(t, 0f, 0.1f, 0.5f)
        if (flare > 0.01f) {
            val r = max(h, 1f) * (0.6f + 1.4f * flare)
            flarePaint.shader = RadialGradient(
                cx, cy, r,
                intArrayOf(
                    Color.argb((235 * flare).toInt(), 255, 255, 255),
                    IslandPalette.withAlpha(p, (190 * flare).toInt()),
                    IslandPalette.withAlpha(s, (60 * flare).toInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.18f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, r, flarePaint)
        }

        // Anamorphic streak: a thin hot core and a soft wide halo, racing outwards.
        val streak = bell(t, 0.02f, 0.16f, 0.62f)
        if (streak > 0.01f) {
            val reach = w * 0.55f * easeOutCubic(seg(t, 0.02f, 0.3f))
            drawStreak(canvas, cx, cy, reach, 1.4f * density, streak, p, hot = true)
            drawStreak(canvas, cx, cy, reach * 1.1f, 6f * density, streak * 0.45f, p, hot = false)
        }

        // Shockwave rings: primary, then a chromatic echo in the secondary hue.
        for ((k, col) in listOf(p, s).withIndex()) {
            val ringT = seg(t, 0.06f + 0.07f * k, 0.6f + 0.07f * k)
            if (ringT > 0f && ringT < 1f) {
                val r = lerp(h * 0.2f, w * 0.62f, easeOutCubic(ringT))
                ringPaint.strokeWidth = lerp(2.4f, 0.6f, ringT) * density
                ringPaint.color = IslandPalette.withAlpha(col, ((170 - 50 * k) * (1f - ringT)).toInt())
                canvas.drawCircle(cx, cy, r, ringPaint)
            }
        }

        // Landing: sparks burst out of the mini core and a holographic scan
        // sweeps the glass once, then the nudge is live.
        val burst = seg(t, 0.74f, 1f)
        if (burst > 0f && burst < 1f) {
            val target0 = landingPoint?.invoke() ?: PointF(h / 2f, cy)
            val e = easeOutCubic(burst)
            for (i in 0 until 16) {
                val a = (i / 16f) * 6.2832f + i * 0.37f
                val speed = (0.6f + (i * 7 % 5) / 5f) * h * 1.1f
                val px = target0.x + kotlin.math.cos(a) * speed * e
                val py = target0.y + kotlin.math.sin(a) * speed * e * 0.7f + h * 0.25f * burst * burst
                sparklePaint.color = IslandPalette.withAlpha(if (i % 3 == 0) Color.WHITE else if (i % 2 == 0) p else s, (240 * (1f - burst)).toInt())
                sparklePaint.strokeWidth = 1.6f * density * (1f - burst * 0.6f)
                canvas.drawPoint(px, py, sparklePaint)
            }
            val scan = seg(t, 0.8f, 1f)
            if (scan > 0f && scan < 1f) {
                val x = lerp(-w * 0.1f, w * 1.1f, easeInOutCubic(scan))
                val band = w * 0.08f
                flarePaint.shader = LinearGradient(
                    x - band, 0f, x + band, 0f,
                    intArrayOf(Color.TRANSPARENT, IslandPalette.withAlpha(IslandPalette.lerp(p, Color.WHITE, 0.5f), (110 * (1f - scan)).toInt()), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP
                )
                canvas.drawRect(x - band, 0f, x + band, h, flarePaint)
            }
        }

        // 2 — emblem title card, 3 — hand-off flight to the mini core.
        val appear = seg(t, 0.08f, 0.5f)
        if (appear <= 0f) return
        val fly = easeInOutCubic(seg(t, 0.58f, 0.75f))
        val target = landingPoint?.invoke() ?: PointF(h / 2f, cy)
        val heroSize = h * 1.05f
        val landSize = 28f * density
        val fade = 1f - seg(t, 0.72f, 0.92f)

        // Motion-blur ghosts trailing the drop-in.
        for (ghost in 3 downTo 0) {
            val gp = (appear - ghost * 0.07f).coerceIn(0f, 1f)
            if (gp <= 0f) continue
            val scale = lerp(2.8f, 1f, easeOutBack(gp))
            val rot = lerp(-38f, 0f, easeOutCubic(gp))
            val size = lerp(heroSize, landSize, fly) * scale
            val px = lerp(cx, target.x, fly)
            val py = lerp(cy, target.y, fly)
            val baseAlpha = easeOutCubic(gp) * fade
            val alpha = if (ghost == 0) baseAlpha else baseAlpha * (0.32f / ghost) * (1f - appear)
            if (alpha < 0.01f) continue
            bitmapPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
            dst.set(px - size / 2f, py - size / 2f, px + size / 2f, py + size / 2f)
            canvas.save()
            canvas.rotate(rot, px, py)
            if (ghost == 0) {
                // Light sweep glints across the metal, clipped to the emblem.
                val sweep = seg(t, 0.36f, 0.66f)
                if (sweep > 0f && sweep < 1f) {
                    val layer = canvas.saveLayer(dst, null)
                    canvas.drawBitmap(bmp, null, dst, bitmapPaint)
                    val band = dst.width() * 0.35f
                    val x0 = lerp(dst.left - band, dst.right + band, sweep)
                    sweepPaint.shader = LinearGradient(
                        x0 - band, dst.top, x0 + band, dst.bottom,
                        intArrayOf(Color.TRANSPARENT, Color.argb(210, 255, 255, 255), Color.TRANSPARENT),
                        null, Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(dst, sweepPaint)
                    canvas.restoreToCount(layer)
                } else {
                    canvas.drawBitmap(bmp, null, dst, bitmapPaint)
                }
            } else {
                canvas.drawBitmap(bmp, null, dst, bitmapPaint)
            }
            canvas.restore()
        }

        // Star glint at the emblem's heart when it settles.
        val glint = bell(t, 0.4f, 0.5f, 0.64f) + 0.8f * bell(t, 0.74f, 0.82f, 0.96f)
        if (glint > 0.01f) {
            val gx = lerp(cx, target.x, fly)
            val gy = lerp(cy, target.y, fly)
            val len = lerp(h * 0.9f, landSize * 0.9f, fly) * glint
            sparklePaint.color = Color.argb((235 * min(glint, 1f)).toInt(), 255, 255, 255)
            sparklePaint.strokeWidth = 1.3f * density
            canvas.drawLine(gx - len, gy, gx + len, gy, sparklePaint)
            canvas.drawLine(gx, gy - len * 0.55f, gx, gy + len * 0.55f, sparklePaint)
            flarePaint.shader = RadialGradient(
                gx, gy, max(len * 0.45f, 1f),
                intArrayOf(Color.argb((220 * min(glint, 1f)).toInt(), 255, 255, 255), IslandPalette.withAlpha(p, 90), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(gx, gy, max(len * 0.45f, 1f), flarePaint)
        }
    }

    private fun drawStreak(
        canvas: Canvas, cx: Float, cy: Float, reach: Float, thickness: Float,
        intensity: Float, color: Int, hot: Boolean
    ) {
        if (reach <= 1f) return
        val core = if (hot) Color.argb((255 * intensity).toInt(), 255, 255, 255)
        else IslandPalette.withAlpha(color, (200 * intensity).toInt())
        streakPaint.shader = LinearGradient(
            cx - reach, cy, cx + reach, cy,
            intArrayOf(
                Color.TRANSPARENT,
                IslandPalette.withAlpha(color, (170 * intensity).toInt()),
                core,
                IslandPalette.withAlpha(color, (170 * intensity).toInt()),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        dst.set(cx - reach, cy - thickness / 2f, cx + reach, cy + thickness / 2f)
        canvas.drawRoundRect(dst, thickness / 2f, thickness / 2f, streakPaint)
    }
}
