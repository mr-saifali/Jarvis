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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Marcus "cinematic" island visuals (v3.8).
 *
 * Pure presentation: these views never touch voice, commands or window
 * geometry. The service only tells them a [IslandMood] and, while the mic is
 * open, the recogniser's RMS level. Every view animates only while it is
 * actually visible on screen and stops itself when hidden or detached.
 */
enum class IslandMood(val primary: Int, val secondary: Int) {
    IDLE(IslandPalette.EMERALD, IslandPalette.CYAN),
    LISTENING(IslandPalette.CYAN, IslandPalette.EMERALD),
    THINKING(IslandPalette.VIOLET, IslandPalette.CYAN),
    SPEAKING(IslandPalette.EMERALD, IslandPalette.VIOLET),
    ERROR(IslandPalette.RED, IslandPalette.AMBER),
    MUTED(IslandPalette.GREY, IslandPalette.SLATE)
}

/** Corner radius (dp) shared by the expanded island glass and its aura rim. */
const val EXPANDED_RADIUS_DP = 32f

object IslandPalette {
    val EMERALD = Color.rgb(3, 236, 93)
    val CYAN = Color.rgb(34, 211, 238)
    val VIOLET = Color.rgb(139, 92, 246)
    val RED = Color.rgb(248, 113, 113)
    val AMBER = Color.rgb(251, 146, 60)
    val GREY = Color.rgb(140, 140, 150)
    val SLATE = Color.rgb(63, 63, 70)
    val IVORY = Color.rgb(242, 241, 236)
    val INK = Color.rgb(5, 5, 8)

    fun lerp(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * f).roundToInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).roundToInt()
        )
    }

    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}

/** Smooth 420ms colour crossfade between moods. */
internal class MoodBlend(initial: IslandMood) {
    var target: IslandMood = initial
        private set
    var primary: Int = initial.primary
        private set
    var secondary: Int = initial.secondary
        private set
    private var fromPrimary = initial.primary
    private var fromSecondary = initial.secondary
    private var startMs = 0L

    fun set(mood: IslandMood) {
        if (mood == target) return
        fromPrimary = primary
        fromSecondary = secondary
        target = mood
        startMs = SystemClock.uptimeMillis()
    }

    /** Advances the blend; true while colours are still changing. */
    fun update(): Boolean {
        val p = ((SystemClock.uptimeMillis() - startMs) / 420f).coerceIn(0f, 1f)
        val e = p * p * (3f - 2f * p)
        primary = IslandPalette.lerp(fromPrimary, target.primary, e)
        secondary = IslandPalette.lerp(fromSecondary, target.secondary, e)
        return p < 1f
    }
}

/** Smoothed 0..1 voice energy from SpeechRecognizer RMS (or synthesised while Marcus speaks). */
internal class VoiceLevel {
    var level = 0f
        private set
    private var target = 0f

    fun push(rmsdB: Float) {
        target = maxOf(target, ((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
    }

    fun tick(seconds: Float, mood: IslandMood) {
        when (mood) {
            IslandMood.SPEAKING -> {
                val syllable = abs(sin(seconds * 7.3f) * sin(seconds * 3.1f + 1f))
                target = 0.3f + 0.55f * syllable
            }
            IslandMood.LISTENING -> target *= 0.93f
            else -> target *= 0.85f
        }
        level += (target - level) * 0.22f
    }
}

/**
 * The Marcus core — a small 3D glass sphere with a living plasma interior,
 * Fresnel rim light, specular highlight and soft bloom.
 *
 *  - [Style.DOT]: the resting point at the top edge (tiny sphere + bloom + lens streak).
 *  - [Style.MINI]: the orb on the left of the compact nudge.
 *  - [Style.HERO]: the big core in the expanded panel, with tilted orbit rings
 *    drawn half behind / half in front of the sphere for real depth, voice
 *    ripples and an anamorphic flare.
 */
class CoreOrbView(context: Context, private val style: Style) : View(context) {

    enum class Style { DOT, MINI, HERO }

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

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val clipPath = Path()
    private val oval = RectF()
    private val matrix = Matrix()

    // Unit shaders centred on (0,0) with radius 1; positioned with a local matrix.
    private var cachedPrimary = 0
    private var cachedSecondary = 0
    private var bloomShader: RadialGradient? = null
    private var sphereShader: RadialGradient? = null
    private var blobAShader: RadialGradient? = null
    private var blobBShader: RadialGradient? = null
    private var specShader: RadialGradient? = null
    private var rimShader: SweepGradient? = null
    private var streakShader: LinearGradient? = null
    private var streakWidth = 0f

    fun pushVoiceLevel(rmsdB: Float) = voice.push(rmsdB)

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        running = isVisible
        if (isVisible) invalidate()
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private fun rebuildShaders(p: Int, s: Int) {
        if (p == cachedPrimary && s == cachedSecondary && sphereShader != null) return
        cachedPrimary = p
        cachedSecondary = s
        val a = IslandPalette::withAlpha
        bloomShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(a(p, 150), a(s, 54), a(s, 0)),
            floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
        )
        sphereShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                IslandPalette.lerp(p, Color.WHITE, 0.62f),
                p,
                IslandPalette.lerp(s, Color.BLACK, 0.38f),
                IslandPalette.lerp(s, Color.BLACK, 0.88f)
            ),
            floatArrayOf(0f, 0.26f, 0.68f, 1f), Shader.TileMode.CLAMP
        )
        blobAShader = RadialGradient(
            0f, 0f, 1f, intArrayOf(a(s, 190), a(s, 0)), null, Shader.TileMode.CLAMP
        )
        blobBShader = RadialGradient(
            0f, 0f, 1f,
            intArrayOf(a(IslandPalette.lerp(p, Color.WHITE, 0.35f), 170), a(p, 0)),
            null, Shader.TileMode.CLAMP
        )
        specShader = RadialGradient(
            0f, 0f, 1f, intArrayOf(Color.argb(235, 255, 255, 255), Color.argb(0, 255, 255, 255)),
            null, Shader.TileMode.CLAMP
        )
        rimShader = SweepGradient(
            0f, 0f,
            intArrayOf(
                a(p, 0), a(IslandPalette.lerp(p, Color.WHITE, 0.5f), 230), a(p, 0),
                a(s, 170), a(p, 0)
            ),
            floatArrayOf(0f, 0.18f, 0.42f, 0.7f, 1f)
        )
        streakShader = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        blend.update()
        val mood = blend.target
        voice.tick(t, mood)
        val lvl = voice.level
        val p = blend.primary
        val s = blend.secondary
        rebuildShaders(p, s)

        val cx = w / 2f
        val cy = h / 2f
        val half = min(w, h) / 2f
        val breathe = 0.5f + 0.5f * sin(t * 6.2831855f / 3.2f)
        val R = when (style) {
            Style.DOT -> 4.6f * density * (1f + 0.07f * breathe + 0.3f * lvl)
            Style.MINI -> half * 0.66f * (1f + 0.12f * lvl)
            Style.HERO -> min(half * 0.46f, 24f * density) * (1f + 0.1f * lvl + 0.025f * breathe)
        }

        // 1) Bloom (elliptical on HERO for an anamorphic, cinematic glow).
        val bloomR = when (style) {
            Style.DOT -> half * (0.78f + 0.16f * breathe + 0.12f * lvl)
            Style.MINI -> half
            Style.HERO -> min(half, R * 2.5f) * (0.9f + 0.08f * breathe + 0.12f * lvl)
        }
        matrix.reset()
        matrix.setScale(bloomR * if (style == Style.HERO) 1.7f else 1f, bloomR)
        matrix.postTranslate(cx, cy)
        bloomShader?.setLocalMatrix(matrix)
        paint.shader = bloomShader
        paint.alpha = when (style) {
            Style.DOT -> (190 + 60 * breathe).roundToInt()
            Style.MINI -> (120 + 90 * lvl).roundToInt()
            Style.HERO -> 255
        }.coerceIn(0, 255)
        if (style == Style.HERO) {
            oval.set(cx - bloomR * 1.7f, cy - bloomR, cx + bloomR * 1.7f, cy + bloomR)
            canvas.drawOval(oval, paint)
        } else {
            canvas.drawCircle(cx, cy, bloomR, paint)
        }
        paint.shader = null
        paint.alpha = 255

        // 2) Anamorphic lens streak.
        if (style != Style.MINI) drawStreak(canvas, w, cx, cy, p, breathe, lvl)

        // 3) Voice ripples behind the sphere.
        if (mood == IslandMood.LISTENING || mood == IslandMood.SPEAKING) {
            val count = if (style == Style.HERO) 3 else 1
            val maxR = if (style == Style.HERO) min(half * 0.98f, R * 2.3f) else half * 0.98f
            if (style != Style.DOT) {
                for (i in 0 until count) {
                    val f = ((t / 1.6f) + i / count.toFloat()) % 1f
                    val rr = R + (maxR - R) * f
                    stroke.shader = null
                    stroke.strokeWidth = (1.2f * density) * (1f - f * 0.5f)
                    stroke.color = IslandPalette.withAlpha(p, ((1f - f) * (90 + 140 * lvl)).roundToInt())
                    canvas.drawCircle(cx, cy, rr, stroke)
                }
            }
        }

        // 4) Orbit rings, back halves (behind the sphere).
        if (style == Style.HERO) drawOrbits(canvas, cx, cy, R, t, mood, p, s, back = true)

        // 5) Sphere body.
        matrix.reset()
        matrix.setScale(R * 1.55f, R * 1.55f)
        matrix.postTranslate(cx - R * 0.36f, cy - R * 0.42f)
        sphereShader?.setLocalMatrix(matrix)
        paint.shader = sphereShader
        canvas.drawCircle(cx, cy, R, paint)
        paint.shader = null

        // 6) Living plasma inside the glass.
        if (R > 3.5f * density) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, R, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val speed = when (mood) {
                IslandMood.THINKING -> 2.6f
                IslandMood.LISTENING, IslandMood.SPEAKING -> 1.7f
                IslandMood.MUTED -> 0.3f
                else -> 0.9f
            }
            val ax = cx + R * 0.48f * cos(t * 1.3f * speed)
            val ay = cy + R * 0.42f * sin(t * 1.1f * speed)
            matrix.reset()
            matrix.setScale(R * (0.85f + 0.3f * lvl), R * (0.85f + 0.3f * lvl))
            matrix.postTranslate(ax, ay)
            blobAShader?.setLocalMatrix(matrix)
            paint.shader = blobAShader
            canvas.drawCircle(ax, ay, R * 1.2f, paint)
            val bx = cx + R * 0.4f * cos(t * 0.9f * speed + 3.1f)
            val by = cy + R * 0.36f * sin(t * 1.4f * speed + 2.2f)
            matrix.reset()
            matrix.setScale(R * 0.7f, R * 0.7f)
            matrix.postTranslate(bx, by)
            blobBShader?.setLocalMatrix(matrix)
            paint.shader = blobBShader
            canvas.drawCircle(bx, by, R, paint)
            paint.shader = null
            // Bottom shade for volume.
            paint.color = Color.argb(70, 0, 0, 0)
            oval.set(cx - R * 1.1f, cy + R * 0.25f, cx + R * 1.1f, cy + R * 1.6f)
            canvas.drawOval(oval, paint)
            canvas.restore()
        }

        // 7) Fresnel rim light, slowly rotating.
        matrix.reset()
        matrix.setRotate((t * if (mood == IslandMood.THINKING) 220f else 70f) % 360f)
        matrix.postTranslate(cx, cy)
        rimShader?.setLocalMatrix(matrix)
        stroke.shader = rimShader
        stroke.strokeWidth = maxOf(0.8f * density, R * 0.09f)
        canvas.drawCircle(cx, cy, R - stroke.strokeWidth / 2f, stroke)
        stroke.shader = null

        // 8) Specular highlight + tiny secondary glint.
        val sr = R * 0.46f
        val sx = cx - R * 0.36f
        val sy = cy - R * 0.44f
        matrix.reset()
        matrix.setScale(sr, sr * 0.62f)
        matrix.postRotate(-28f)
        matrix.postTranslate(sx, sy)
        specShader?.setLocalMatrix(matrix)
        paint.shader = specShader
        canvas.drawCircle(sx, sy, sr, paint)
        paint.shader = null
        paint.color = Color.argb(90, 255, 255, 255)
        canvas.drawCircle(cx + R * 0.42f, cy + R * 0.5f, maxOf(R * 0.07f, 0.6f * density), paint)

        // 9) Orbit rings, front halves.
        if (style == Style.HERO) drawOrbits(canvas, cx, cy, R, t, mood, p, s, back = false)

        // 10) Thinking spinner around MINI / HERO.
        if (mood == IslandMood.THINKING && style != Style.DOT) {
            val ringR = if (style == Style.MINI) min(half - 1.2f * density, R * 1.36f) else R * 1.28f
            oval.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
            val start = (t * 300f) % 360f
            stroke.strokeWidth = 1.6f * density
            stroke.color = IslandPalette.lerp(p, Color.WHITE, 0.3f)
            canvas.drawArc(oval, start, 86f, false, stroke)
            stroke.color = IslandPalette.withAlpha(s, 150)
            canvas.drawArc(oval, start + 180f, 48f, false, stroke)
        }

        if (running) {
            if (style == Style.DOT) postInvalidateDelayed(33) else postInvalidateOnAnimation()
        }
    }

    private fun drawStreak(canvas: Canvas, w: Float, cx: Float, cy: Float, p: Int, breathe: Float, lvl: Float) {
        val sw = if (style == Style.HERO) w * 0.86f else w * 0.84f
        if (streakShader == null || streakWidth != sw) {
            streakWidth = sw
            streakShader = LinearGradient(
                -sw / 2f, 0f, sw / 2f, 0f,
                intArrayOf(
                    IslandPalette.withAlpha(p, 0),
                    IslandPalette.withAlpha(p, 120),
                    Color.argb(230, 255, 255, 255),
                    IslandPalette.withAlpha(p, 120),
                    IslandPalette.withAlpha(p, 0)
                ),
                floatArrayOf(0f, 0.32f, 0.5f, 0.68f, 1f), Shader.TileMode.CLAMP
            )
        }
        matrix.reset()
        matrix.setTranslate(cx, cy)
        streakShader?.setLocalMatrix(matrix)
        paint.shader = streakShader
        paint.alpha = when (style) {
            Style.DOT -> (60 + 70 * breathe).roundToInt()
            else -> (90 + 60 * breathe + 90 * lvl).roundToInt()
        }.coerceIn(0, 255)
        val th = (if (style == Style.HERO) 1.4f else 0.9f) * density
        canvas.drawRect(cx - sw / 2f, cy - th / 2f, cx + sw / 2f, cy + th / 2f, paint)
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawOrbits(
        canvas: Canvas, cx: Float, cy: Float, R: Float, t: Float,
        mood: IslandMood, p: Int, s: Int, back: Boolean
    ) {
        val speed = when (mood) {
            IslandMood.THINKING -> 2.6f
            IslandMood.LISTENING -> 1.5f
            IslandMood.SPEAKING -> 1.8f
            IslandMood.MUTED -> 0.25f
            else -> 0.8f
        }
        for (i in 0 until 2) {
            val rx = R * (1.95f + i * 0.4f)
            val ry = rx * (0.24f + i * 0.04f)
            val tilt = if (i == 0) -16f else 21f
            canvas.save()
            canvas.rotate(tilt, cx, cy)
            oval.set(cx - rx, cy - ry, cx + rx, cy + ry)
            stroke.shader = null
            stroke.strokeWidth = (if (back) 0.8f else 1.1f) * density
            val ringColor = if (i == 0) p else s
            stroke.color = IslandPalette.withAlpha(ringColor, if (back) 46 else 120)
            // 180..360 = upper half = far side (behind the sphere).
            canvas.drawArc(oval, if (back) 180f else 0f, 180f, false, stroke)

            val theta = t * speed * (if (i == 0) 1f else -0.8f) + i * 3.14159f
            val bx = cx + rx * cos(theta)
            val by = cy + ry * sin(theta)
            val behind = sin(theta) < 0f
            if (behind == back) {
                val beadR = (if (behind) 1.4f else 2.1f) * density
                paint.color = IslandPalette.withAlpha(ringColor, if (behind) 70 else 90)
                canvas.drawCircle(bx, by, beadR * 2.6f, paint)
                paint.color = IslandPalette.lerp(ringColor, Color.WHITE, if (behind) 0.2f else 0.55f)
                paint.alpha = if (behind) 150 else 255
                canvas.drawCircle(bx, by, beadR, paint)
                paint.alpha = 255
            }
            canvas.restore()
        }
    }
}

/**
 * Voice-reactive bar waveform. LISTENING follows the mic RMS, SPEAKING is
 * synthesised, THINKING shows a travelling shimmer, idle states rest as a calm
 * line of dots.
 */
class IslandWaveView(context: Context, private val bars: Int) : View(context) {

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
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var shader: LinearGradient? = null
    private var shaderW = 0f
    private var shaderP = 0
    private var shaderS = 0

    fun pushVoiceLevel(rmsdB: Float) = voice.push(rmsdB)

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        running = isVisible
        if (isVisible) invalidate()
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || bars <= 0) return
        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        blend.update()
        val mood = blend.target
        voice.tick(t, mood)
        val lvl = voice.level
        val p = blend.primary
        val s = blend.secondary
        if (shader == null || shaderW != w || shaderP != p || shaderS != s) {
            shaderW = w
            shaderP = p
            shaderS = s
            shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(IslandPalette.withAlpha(s, 160), p, IslandPalette.lerp(p, Color.WHITE, 0.4f), p, IslandPalette.withAlpha(s, 160)),
                floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f), Shader.TileMode.CLAMP
            )
        }
        paint.shader = shader
        val barW = if (bars <= 6) 2.6f * density else 2.2f * density
        paint.strokeWidth = barW
        val step = if (bars == 1) 0f else (w - barW) / (bars - 1)
        val cy = h / 2f
        val minH = barW
        val maxH = h - barW
        for (i in 0 until bars) {
            val x = barW / 2f + i * step
            val u = if (bars == 1) 0.5f else i / (bars - 1f)
            val bell = 0.35f + 0.65f * sin(u * 3.14159f)
            val env = when (mood) {
                IslandMood.LISTENING, IslandMood.SPEAKING -> {
                    val wobble = 0.35f + 0.65f * abs(sin(t * (5.2f + (i % 3) * 1.7f) + i * 0.9f))
                    0.1f + (0.25f + lvl) * wobble * bell
                }
                IslandMood.THINKING -> {
                    val pos = (t * 0.9f) % 1.3f - 0.15f
                    val d = u - pos
                    0.1f + 0.6f * exp(-d * d * 60f)
                }
                else -> 0.06f + 0.03f * sin(t * 1.6f + i * 0.5f)
            }.coerceIn(0f, 1f)
            val bh = minH + (maxH - minH) * env
            paint.alpha = if (mood == IslandMood.MUTED) 110 else 255
            canvas.drawLine(x, cy - bh / 2f + barW / 2f, x, cy + bh / 2f - barW / 2f + 0.01f, paint)
        }
        paint.shader = null
        if (running) postInvalidateOnAnimation()
    }
}
