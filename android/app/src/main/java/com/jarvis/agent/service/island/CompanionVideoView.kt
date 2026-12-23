package com.jarvis.agent.service.island

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.jarvis.agent.R
import kotlin.math.PI
import kotlin.math.sin

/**
 * Cinematic hero for the expanded island: a looping 3D-animated anime companion
 * (she spins, plays with her orb and works the holo panels) inside a rounded
 * 16:9 window, with a mood-tinted glow rim, voice-reactive zoom, a soft light
 * sweep on entrance and a flash when an answer lands.
 *
 * Pure presentation: if the video can't play, a still poster shows instead.
 */
class CompanionVideoView(context: Context) : FrameLayout(context) {

    var mood: IslandMood
        get() = blend.target
        set(value) {
            if (value == blend.target) return
            blend.set(value)
            applySpeed()
            overlay.invalidate()
        }

    private val density = resources.displayMetrics.density
    private val blend = MoodBlend(IslandMood.IDLE)
    private val voice = VoiceLevel()
    private val startMs = SystemClock.uptimeMillis()
    /** Rounded corner of the clip; follows the panel it fills. */
    var cornerPx = 20f * density
        set(value) { field = value; invalidateOutline() }

    /** true = own 16:9 box; false = fill the parent (used as the panel background). */
    var keepAspect = true
        set(value) { field = value; requestLayout() }

    private var videoW = 0
    private var videoH = 0

    private val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        runCatching { setImageResource(R.drawable.marcus_companion_poster) }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val texture = TextureView(context).apply { alpha = 0f }
    private val overlay = Overlay(context)

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var prepared = false
    private var visibleNow = false
    private var entranceStartMs = -1L
    private var cheerUntilMs = 0L

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
            }
        }
        setBackgroundColor(Color.rgb(8, 5, 18))
        addView(poster, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                surface = Surface(st)
                openPlayer()
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = applyCrop()
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                releasePlayer()
                surface?.release()
                surface = null
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!keepAspect) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (w * 9f / 16f).toInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }

    fun pushVoiceLevel(rmsdB: Float) = voice.push(rmsdB)

    /** Cinematic reveal when the expanded panel opens. */
    fun playEntrance() {
        entranceStartMs = SystemClock.uptimeMillis()
        scaleX = 0.9f; scaleY = 0.9f
        animate().scaleX(1f).scaleY(1f).setDuration(620).setInterpolator(OvershootInterpolator(1.3f)).start()
        runCatching { player?.takeIf { prepared }?.seekTo(0) }
        overlay.invalidate()
    }

    /** Short bright flash + sparkle when an answer arrives. */
    fun cheer() {
        cheerUntilMs = SystemClock.uptimeMillis() + 900
        overlay.invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visibleNow = isVisible
        runCatching {
            val p = player ?: return@runCatching
            if (!prepared) return@runCatching
            if (isVisible && !p.isPlaying) p.start() else if (!isVisible && p.isPlaying) p.pause()
        }
        if (isVisible) overlay.invalidate()
    }

    override fun onDetachedFromWindow() {
        releasePlayer()
        super.onDetachedFromWindow()
    }

    private fun openPlayer() {
        val s = surface ?: return
        releasePlayer()
        runCatching {
            val afd = resources.openRawResourceFd(R.raw.marcus_companion_loop) ?: return
            val mp = MediaPlayer()
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            mp.setSurface(s)
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener {
                prepared = true
                applySpeed()
                if (visibleNow) it.start()
            }
            mp.setOnVideoSizeChangedListener { _, vw, vh ->
                videoW = vw; videoH = vh
                applyCrop()
            }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    texture.animate().alpha(1f).setDuration(260).start()
                }
                false
            }
            mp.setOnErrorListener { _, _, _ ->
                texture.alpha = 0f // poster stays visible
                true
            }
            player = mp
            mp.prepareAsync()
        }.onFailure { texture.alpha = 0f }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateOutline()
        applyCrop()
    }

    /** Centre-crops the footage into whatever shape the view has (no stretching). */
    private fun applyCrop() {
        val vw = texture.width.toFloat()
        val vh = texture.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH
        val viewAspect = vw / vh
        val sx: Float
        val sy: Float
        if (videoAspect > viewAspect) { sx = videoAspect / viewAspect; sy = 1f } else { sx = 1f; sy = viewAspect / videoAspect }
        // Bias slightly upward so her face stays in frame in short, wide panels.
        val m = android.graphics.Matrix()
        m.setScale(sx, sy, vw / 2f, vh * 0.42f)
        texture.setTransform(m)
    }

    private fun releasePlayer() {
        prepared = false
        runCatching { player?.release() }
        player = null
    }

    private fun applySpeed() {
        val p = player ?: return
        if (!prepared) return
        val speed = when (blend.target) {
            IslandMood.THINKING -> 1.25f
            IslandMood.SPEAKING -> 1.1f
            else -> 1f
        }
        runCatching {
            val wasPlaying = p.isPlaying
            p.playbackParams = p.playbackParams.setSpeed(speed)
            if (!wasPlaying && !visibleNow) p.pause()
        }
    }

    /** Glow rim, vignette, bottom fade, entrance light sweep and answer flash. */
    private inner class Overlay(context: Context) : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()
        private var shadedW = -1
        private var shadedH = -1
        private var fadeShader: Shader? = null
        private var vignette: Shader? = null

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val now = SystemClock.uptimeMillis()
            val t = (now - startMs) / 1000f
            blend.update()
            val m = blend.target
            voice.tick(t, m)
            val v = voice.level
            val p = blend.primary
            val s = blend.secondary

            // Voice-reactive push-in on the footage.
            val zoom = 1.04f + when (m) {
                IslandMood.LISTENING -> 0.05f * v
                IslandMood.SPEAKING -> 0.03f * v
                else -> 0.008f * sin(t * 2f * PI.toFloat() / 6f)
            }
            texture.scaleX = zoom; texture.scaleY = zoom
            poster.scaleX = zoom; poster.scaleY = zoom

            if (shadedW != width || shadedH != height) {
                shadedW = width; shadedH = height
                fadeShader = if (keepAspect) LinearGradient(0f, h * 0.55f, 0f, h,
                    Color.argb(0, 8, 5, 18), Color.argb(215, 8, 5, 18), Shader.TileMode.CLAMP)
                else LinearGradient(0f, 0f, 0f, h,
                    intArrayOf(Color.argb(70, 4, 2, 10), Color.argb(40, 4, 2, 10), Color.argb(170, 4, 2, 10)),
                    floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
                vignette = RadialGradient(w / 2f, h / 2f, w * 0.75f,
                    intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(0, 0, 0, 0), Color.argb(150, 0, 0, 0)),
                    floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            }
            fill.shader = vignette
            canvas.drawRect(0f, 0f, w, h, fill)
            fill.shader = fadeShader
            canvas.drawRect(0f, 0f, w, h, fill)
            fill.shader = null

            // Mood tint wash, very light.
            fill.color = IslandPalette.withAlpha(p, (18 + 30 * v).toInt())
            canvas.drawRect(0f, 0f, w, h, fill)

            // Entrance: diagonal light sweep + fade from black.
            if (entranceStartMs > 0) {
                val e = ((now - entranceStartMs) / 900f).coerceIn(0f, 1f)
                fill.color = Color.argb((255 * (1f - DecelerateInterpolator(1.6f).getInterpolation(e))).toInt(), 4, 2, 10)
                canvas.drawRect(0f, 0f, w, h, fill)
                val x = -w * 0.4f + e * w * 1.8f
                fill.shader = LinearGradient(x - w * 0.18f, 0f, x + w * 0.18f, h,
                    intArrayOf(Color.argb(0, 255, 255, 255), Color.argb((120 * (1f - e)).toInt(), 255, 255, 255), Color.argb(0, 255, 255, 255)),
                    null, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w, h, fill)
                fill.shader = null
                if (e >= 1f) entranceStartMs = -1L
            }

            // Answer flash.
            if (now < cheerUntilMs) {
                val c = ((cheerUntilMs - now) / 900f).coerceIn(0f, 1f)
                fill.color = IslandPalette.withAlpha(IslandPalette.lerp(p, Color.WHITE, 0.6f), (70 * c * c).toInt())
                canvas.drawRect(0f, 0f, w, h, fill)
            }

            // Glowing rim, breathing with mood / voice.
            val pulse = 0.5f + 0.5f * sin(t * 2.2f)
            val glow = when (m) {
                IslandMood.LISTENING -> 0.55f + 0.45f * v
                IslandMood.THINKING -> 0.35f + 0.35f * pulse
                IslandMood.SPEAKING -> 0.45f + 0.5f * v
                else -> 0.25f + 0.1f * pulse
            }
            val half = 0.75f * density
            rect.set(half, half, w - half, h - half)
            stroke.shader = LinearGradient(0f, 0f, w, h, IslandPalette.withAlpha(p, (255 * glow).toInt()),
                IslandPalette.withAlpha(s, (200 * glow).toInt()), Shader.TileMode.CLAMP)
            stroke.strokeWidth = 1.5f * density
            canvas.drawRoundRect(rect, cornerPx, cornerPx, stroke)
            stroke.shader = null
            stroke.strokeWidth = 5f * density
            stroke.color = IslandPalette.withAlpha(p, (40 * glow).toInt())
            canvas.drawRoundRect(rect, cornerPx, cornerPx, stroke)

            if (isShown) postInvalidateOnAnimation()
        }
    }
}
