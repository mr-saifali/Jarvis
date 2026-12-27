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
 * Cinematic companion for the expanded island: the user's anime girl in her
 * emerald aurora night, as four looping clips (idle, listening, thinking,
 * answering). Each mood crossfades into its clip, so she reacts to what is
 * happening; all clips start and end on the same frame, so loops are seamless.
 * Mood-tinted glow rim, voice-reactive push-in, entrance light sweep and a
 * flash when an answer lands.
 *
 * Pure presentation: if a clip can't play, the still poster shows instead.
 */
class CompanionVideoView(context: Context) : FrameLayout(context) {

    var mood: IslandMood
        get() = blend.target
        set(value) {
            if (value == blend.target) return
            blend.set(value)
            switchClip(clipFor(value))
            applySpeed(active)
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

    private val poster = ImageView(context).apply {
        scaleType = ImageView.ScaleType.MATRIX
        runCatching { setImageResource(R.drawable.marcus_companion_poster) }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** One video layer with its own player; two of them crossfade between moods. */
    private inner class Slot {
        val texture = TextureView(context).apply { alpha = 0f }
        var player: MediaPlayer? = null
        var surface: Surface? = null
        var prepared = false
        var clip = 0
        var videoW = 0
        var videoH = 0
        /** A clip was asked for before the surface existed; open it once it does. */
        var pending = false

        init {
            texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    surface = Surface(st)
                    if (this@Slot === active || pending) open(clip.takeIf { it != 0 } ?: clipFor(blend.target), fadeIn = true)
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = crop()
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    release()
                    surface?.release()
                    surface = null
                    return true
                }
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
            }
        }

        fun open(res: Int, fadeIn: Boolean) {
            val s = surface ?: run { clip = res; pending = true; return }
            pending = false
            release()
            clip = res
            runCatching {
                val afd = resources.openRawResourceFd(res) ?: return
                val mp = MediaPlayer()
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                mp.setSurface(s)
                mp.isLooping = true
                mp.setVolume(0f, 0f)
                mp.setOnPreparedListener {
                    prepared = true
                    applySpeed(this)
                    if (visibleNow) it.start()
                }
                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                    videoW = vw; videoH = vh
                    crop()
                }
                mp.setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && fadeIn) {
                        crossfadeTo(this)
                    }
                    false
                }
                mp.setOnErrorListener { _, _, _ ->
                    texture.alpha = 0f
                    true
                }
                player = mp
                mp.prepareAsync()
            }.onFailure { texture.alpha = 0f }
        }

        fun release() {
            prepared = false
            runCatching { player?.release() }
            player = null
        }

        /** Fills the panel; bias toward the top so her face always stays in frame. */
        fun crop() {
            val vw = texture.width.toFloat()
            val vh = texture.height.toFloat()
            if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
            texture.setTransform(cropMatrix(vw, vh, videoW.toFloat(), videoH.toFloat()))
        }
    }

    private val slotA = Slot()
    private val slotB = Slot()
    private var active = slotA
    private val overlay = Overlay(context)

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
        setBackgroundColor(Color.rgb(4, 14, 10))
        addView(poster, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(slotA.texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(slotB.texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        slotA.clip = clipFor(IslandMood.IDLE)
    }

    /**
     * Clip per mood. Listening, thinking and answering each have their own clip.
     * Idle covers everything else.
     */
    private fun clipFor(m: IslandMood): Int = when (m) {
        IslandMood.LISTENING -> R.raw.marcus_clip_listening
        IslandMood.THINKING -> R.raw.marcus_clip_thinking
        IslandMood.SPEAKING -> R.raw.marcus_clip_answering
        else -> R.raw.marcus_clip_idle
    }

    private fun speedFor(m: IslandMood): Float = when (m) {
        IslandMood.SPEAKING -> 1f
        else -> 1f
    }

    private fun applySpeed(slot: Slot) {
        val p = slot.player ?: return
        if (!slot.prepared || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M) return
        runCatching {
            val wasPlaying = p.isPlaying
            p.playbackParams = p.playbackParams.setSpeed(speedFor(blend.target))
            if (!wasPlaying) p.pause()
        }
    }

    /** Opens the mood's clip on the idle layer; it fades in over the current one once it renders. */
    private fun switchClip(res: Int) {
        if (active.clip == res && active.player != null) return
        val next = if (active === slotA) slotB else slotA
        if (next.clip == res && next.player != null) { crossfadeTo(next); return }
        next.open(res, fadeIn = true)
    }

    private fun crossfadeTo(slot: Slot) {
        val old = if (slot === slotA) slotB else slotA
        active = slot
        slot.texture.bringToFront()
        overlay.bringToFront()
        slot.texture.animate().cancel()
        slot.texture.animate().alpha(1f).setDuration(420).withEndAction {
            if (active === slot) {
                old.texture.alpha = 0f
                old.release()
            }
        }.start()
    }

    private fun cropMatrix(vw: Float, vh: Float, srcW: Float, srcH: Float): android.graphics.Matrix {
        val videoAspect = srcW / srcH
        val viewAspect = vw / vh
        val sx: Float
        val sy: Float
        if (videoAspect > viewAspect) { sx = videoAspect / viewAspect; sy = 1f } else { sx = 1f; sy = viewAspect / videoAspect }
        val m = android.graphics.Matrix()
        // Pivot near the top: short, wide panels lose the bottom (knees), not her face.
        m.setScale(sx, sy, vw / 2f, vh * 0.12f)
        return m
    }

    private fun cropPoster() {
        val d = poster.drawable ?: return
        val vw = poster.width.toFloat()
        val vh = poster.height.toFloat()
        if (vw <= 0f || vh <= 0f || d.intrinsicWidth <= 0) return
        val scale = maxOf(vw / d.intrinsicWidth, vh / d.intrinsicHeight)
        val m = android.graphics.Matrix()
        m.setScale(scale, scale)
        val dx = (vw - d.intrinsicWidth * scale) / 2f
        val dy = (vh - d.intrinsicHeight * scale) * 0.12f
        m.postTranslate(dx, dy)
        poster.imageMatrix = m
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
        runCatching { active.player?.takeIf { active.prepared }?.seekTo(0) }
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
        for (slot in listOf(slotA, slotB)) runCatching {
            val p = slot.player ?: return@runCatching
            if (!slot.prepared) return@runCatching
            if (isVisible && !p.isPlaying) p.start() else if (!isVisible && p.isPlaying) p.pause()
        }
        if (isVisible) overlay.invalidate()
    }

    override fun onDetachedFromWindow() {
        slotA.release()
        slotB.release()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateOutline()
        slotA.crop()
        slotB.crop()
        post { cropPoster() }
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
            for (v2 in listOf(slotA.texture, slotB.texture, poster)) { v2.pivotY = 0f; v2.scaleX = zoom; v2.scaleY = zoom }

            if (shadedW != width || shadedH != height) {
                shadedW = width; shadedH = height
                fadeShader = if (keepAspect) LinearGradient(0f, h * 0.55f, 0f, h,
                    Color.argb(0, 4, 14, 10), Color.argb(215, 4, 14, 10), Shader.TileMode.CLAMP)
                else LinearGradient(0f, 0f, 0f, h,
                    intArrayOf(Color.argb(40, 2, 8, 6), Color.argb(10, 2, 8, 6), Color.argb(175, 2, 8, 6)),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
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
