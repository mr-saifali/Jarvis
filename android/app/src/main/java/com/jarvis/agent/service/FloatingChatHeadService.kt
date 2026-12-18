package com.jarvis.agent.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Floating Chat Head — Camera-sized pill + Voice Jarvis interface
 *
 * - 12dp circular pill (punch-hole camera size)
 * - Tap → Voice overlay opens (sunne + bolne wala Jarvis)
 * - Speech recognition → send to Brain → TTS speak response
 * - Draggable anywhere on screen
 * - Auto-close after inactivity
 */
class FloatingChatHeadService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var voiceOverlay: View
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var overlayParams: WindowManager.LayoutParams

    private var overlayOpen = false
    private var dragging = false
    private var startX = 0f
    private var startY = 0f
    private var initialX = 0
    private var initialY = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private var autoCloseRunnable: Runnable? = null

    // Voice components
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    // Overlay UI references
    private lateinit var statusText: TextView
    private lateinit var responseText: TextView
    private lateinit var reactorView: View
    private var reactorAnimator: android.animation.ValueAnimator? = null

    companion object {
        // Camera-sized pill (punch-hole camera ~10-12dp)
        private const val PILL_SIZE_DP = 14
        private const val OVERLAY_WIDTH_DP = 300
        private const val OVERLAY_HEIGHT_DP = 380
        private const val AUTO_CLOSE_MS = 15000L

        // Obsidian Void theme
        private const val VOID_BLACK = 0xFF030508.toInt()
        private const val ARC_CYAN = 0xFF00E5FF.toInt()
        private const val ARC_CYAN_DIM = 0xFF0088AA.toInt()
        private const val TITANIUM_GOLD = 0xFFF5C451.toInt()
        private const val ICE_WHITE = 0xFFF2F8FF.toInt()
        private const val MUTED_SLATE = 0xFF6C8198.toInt()
        private const val SUCCESS_NEON = 0xFF00FF88.toInt()

        fun start(context: Context) {
            val intent = Intent(context, FloatingChatHeadService::class.java)
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, FloatingChatHeadService::class.java)
            context.stopService(intent)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initTTS()
        createBubble()
        createVoiceOverlay()
    }

    private fun initTTS() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                val result = engine.setLanguage(Locale.UK)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.US)
                }
                engine.setPitch(0.95f)
                engine.setSpeechRate(1.03f)
                ttsReady = true
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble() {
        // Camera-sized circular pill
        bubbleView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(VOID_BLACK)
                setStroke(dp(2), ARC_CYAN)
            }
            elevation = dp(4).toFloat()
        }

        // Tiny "J" indicator
        val bubbleContainer = FrameLayout(this).apply {
            addView(bubbleView)
            val jText = TextView(this@FloatingChatHeadService).apply {
                text = "J"
                setTextColor(ARC_CYAN)
                textSize = 8f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            addView(jText, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { gravity = Gravity.CENTER })
        }

        val pillSize = dp(PILL_SIZE_DP)
        params = WindowManager.LayoutParams(
            pillSize,
            pillSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels / 2) - (pillSize / 2)
            y = dp(80)
        }

        // Touch: drag + tap
        bubbleContainer.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    startX = event.rawX
                    startY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        dragging = true
                    }
                    if (dragging) {
                        params.x = initialX + dx.toInt()
                        params.y = initialY + dy.toInt()
                        windowManager.updateViewLayout(bubbleContainer, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        toggleVoiceOverlay()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubbleContainer, params)
    }

    private fun createVoiceOverlay() {
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0xF0030508.toInt())
                setStroke(dp(1), 0x2900E5FF.toInt())
            }
            elevation = dp(24).toFloat()
            setPadding(dp(24), dp(24), dp(24), dp(24))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // Header
        val header = TextView(this).apply {
            text = "J.A.R.V.I.S."
            setTextColor(ARC_CYAN)
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.3f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        }
        overlay.addView(header)

        val subheader = TextView(this).apply {
            text = "VOICE INTERFACE"
            setTextColor(MUTED_SLATE)
            textSize = 8f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.2f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        }
        overlay.addView(subheader)

        // Arc Reactor (animated circle)
        reactorView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x1A00E5FF.toInt())
                setStroke(dp(3), ARC_CYAN)
            }
            elevation = dp(8).toFloat()
        }
        val reactorContainer = FrameLayout(this).apply {
            addView(reactorView, FrameLayout.LayoutParams(dp(80), dp(80)).apply {
                gravity = Gravity.CENTER
            })
            // Inner glow
            val innerGlow = View(this@FloatingChatHeadService).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x4400E5FF.toInt())
                }
            }
            addView(innerGlow, FrameLayout.LayoutParams(dp(40), dp(40)).apply {
                gravity = Gravity.CENTER
            })
            // Center dot
            val centerDot = View(this@FloatingChatHeadService).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ARC_CYAN)
                }
            }
            addView(centerDot, FrameLayout.LayoutParams(dp(12), dp(12)).apply {
                gravity = Gravity.CENTER
            })
        }
        val reactorLP = LinearLayout.LayoutParams(dp(80), dp(80)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        }
        overlay.addView(reactorContainer, reactorLP)

        // Status text
        statusText = TextView(this).apply {
            text = "TAP TO SPEAK"
            setTextColor(ARC_CYAN)
            textSize = 10f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.15f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        overlay.addView(statusText)

        // Response text
        responseText = TextView(this).apply {
            text = ""
            setTextColor(ICE_WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
            maxLines = 6
        }
        overlay.addView(responseText)

        // Tap reactor to speak
        reactorContainer.setOnClickListener {
            startListening()
        }

        // Close button
        val closeBtn = TextView(this).apply {
            text = "✕ CLOSE"
            setTextColor(MUTED_SLATE)
            textSize = 9f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.15f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0x1100E5FF.toInt())
                setStroke(dp(1), 0x2900E5FF.toInt())
            }
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        closeBtn.setOnClickListener { collapseOverlay() }
        val closeLP = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        overlay.addView(closeBtn, closeLP)

        voiceOverlay = overlay
        overlayParams = WindowManager.LayoutParams(
            dp(OVERLAY_WIDTH_DP),
            dp(OVERLAY_HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(60)
        }
    }

    private fun toggleVoiceOverlay() {
        if (overlayOpen) {
            collapseOverlay()
        } else {
            expandOverlay()
        }
    }

    private fun expandOverlay() {
        overlayOpen = true
        try {
            windowManager.addView(voiceOverlay, overlayParams)
            voiceOverlay.scaleX = 0.7f
            voiceOverlay.scaleY = 0.7f
            voiceOverlay.alpha = 0f
            voiceOverlay.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(300)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
            startReactorAnimation()
            statusText.text = "TAP REACTOR TO SPEAK"
            responseText.text = ""
        } catch (e: Exception) { /* already added */ }
        scheduleAutoClose()
    }

    private fun collapseOverlay() {
        overlayOpen = false
        cancelAutoClose()
        stopListening()
        stopReactorAnimation()
        voiceOverlay.animate()
            .scaleX(0.7f).scaleY(0.7f).alpha(0f)
            .setDuration(200)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                try { windowManager.removeView(voiceOverlay) } catch (e: Exception) {}
            }
            .start()
    }

    private fun startReactorAnimation() {
        reactorAnimator?.cancel()
        reactorAnimator = android.animation.ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 4000
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val rotation = anim.animatedValue as Float
                reactorView.rotation = rotation
                // Pulse effect
                val pulse = 0.8f + 0.2f * Math.sin(Math.toRadians(rotation.toDouble())).toFloat()
                reactorView.alpha = pulse
            }
            start()
        }
    }

    private fun stopReactorAnimation() {
        reactorAnimator?.cancel()
        reactorAnimator = null
    }

    private fun startListening() {
        statusText.text = "LISTENING..."
        statusText.setTextColor(TITANIUM_GOLD)
        responseText.text = ""

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = "VOICE NOT AVAILABLE"
            statusText.setTextColor(0xFFFF4D6A.toInt())
            return
        }

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) {}
            override fun onBeginningOfSpeech() {
                statusText.text = "SPEAK NOW..."
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                statusText.text = "PROCESSING..."
            }
            override fun onError(error: Int) {
                statusText.text = "TAP TO RETRY"
                statusText.setTextColor(ARC_CYAN)
            }
            override fun onResults(results: android.os.Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.trim()
                if (!spoken.isNullOrEmpty()) {
                    processVoiceCommand(spoken)
                } else {
                    statusText.text = "DIDN'T CATCH THAT"
                    statusText.setTextColor(0xFFFF4D6A.toInt())
                }
            }
            override fun onPartialResults(partialResults: android.os.Bundle?) {}
            override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speechRecognizer?.startListening(intent)
        scheduleAutoClose()
    }

    private fun stopListening() {
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
    }

    private fun processVoiceCommand(command: String) {
        statusText.text = "THINKING..."
        statusText.setTextColor(TITANIUM_GOLD)
        responseText.text = "\"$command\""

        scope.launch {
            try {
                val config = JarvisConfig(applicationContext)
                val api = JarvisApiClient(config)
                val response = api.sendChatMessage(command)
                val reply = response.optString("reply", response.optString("content", "Sorry, kuch gadbad ho gayi."))
                launch(Dispatchers.Main) {
                    statusText.text = "JARVIS"
                    statusText.setTextColor(SUCCESS_NEON)
                    responseText.text = reply
                    speakReply(reply)
                }
            } catch (e: Exception) {
                launch(Dispatchers.Main) {
                    statusText.text = "ERROR"
                    statusText.setTextColor(0xFFFF4D6A.toInt())
                    responseText.text = "Connection failed: ${e.message}"
                }
            }
        }
    }

    private fun speakReply(text: String) {
        if (ttsReady && tts != null) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_${System.currentTimeMillis()}")
        }
    }

    private fun scheduleAutoClose() {
        cancelAutoClose()
        autoCloseRunnable = Runnable {
            if (overlayOpen) collapseOverlay()
        }
        handler.postDelayed(autoCloseRunnable!!, AUTO_CLOSE_MS)
    }

    private fun cancelAutoClose() {
        autoCloseRunnable?.let { handler.removeCallbacks(it) }
        autoCloseRunnable = null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    override fun onDestroy() {
        super.onDestroy()
        cancelAutoClose()
        stopListening()
        stopReactorAnimation()
        tts?.shutdown()
        scope.cancel()
        try { windowManager.removeView(voiceOverlay) } catch (e: Exception) {}
        try {
            val parent = bubbleView.parent as? View
            parent?.let { windowManager.removeView(it) }
        } catch (e: Exception) {}
    }
}
