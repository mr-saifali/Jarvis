package com.jarvis.agent.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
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
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jarvis.agent.data.JarvisApiClient
import com.jarvis.agent.data.JarvisConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Floating Chat Head — Spotify-style nudge bubble
 *
 * - Upper-middle me dikhata hai (draggable)
 * - Tap karo → expand hota hai (chat panel)
 * - Type karo → Brain ko bhejo → response dikhao
 * - Kuch seconds me auto-collapse
 * - Drag karke kahin bhi le jao
 */
class FloatingChatHeadService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var bubbleView: View
    private lateinit var chatPanel: View
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams

    private var expanded = false
    private var dragging = false
    private var startX = 0f
    private var startY = 0f
    private var initialX = 0
    private var initialY = 0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private var autoCollapseRunnable: Runnable? = null

    companion object {
        private const val BUBBLE_SIZE_DP = 52
        private const val PANEL_WIDTH_DP = 320
        private const val PANEL_HEIGHT_DP = 400
        private const val AUTO_COLLAPSE_MS = 5000L
        private const val BUBBLE_COLOR = 0xFF0A0E17.toInt()
        private const val ACCENT_COLOR = 0xFF22D3EE.toInt()
        private const val TEXT_COLOR = 0xFFE2E8F0.toInt()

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

        createBubble()
        createChatPanel()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble() {
        // Bubble view — circular J logo
        bubbleView = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(BUBBLE_COLOR)
                setStroke(dp(2), ACCENT_COLOR)
            }
            elevation = dp(8).toFloat()
        }

        // Add "J" text overlay
        val bubbleContainer = FrameLayout(this).apply {
            addView(bubbleView)
            val jText = TextView(this@FloatingChatHeadService).apply {
                text = "J"
                setTextColor(ACCENT_COLOR)
                textSize = 20f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            addView(jText, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { gravity = Gravity.CENTER })
        }

        val bubbleSize = dp(BUBBLE_SIZE_DP)
        params = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels / 2) - (bubbleSize / 2)
            y = dp(80) // Upper-middle
        }

        // Touch handling: drag + tap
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
                    if (Math.abs(dx) > dp(10) || Math.abs(dy) > dp(10)) {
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
                        togglePanel()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(bubbleContainer, params)
    }

    private fun createChatPanel() {
        val panelLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xF00A0F1A.toInt())
                setStroke(dp(1), 0x3322D3EE.toInt())
            }
            elevation = dp(16).toFloat()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Header
        val header = TextView(this).apply {
            text = "J.A.R.V.I.S."
            setTextColor(ACCENT_COLOR)
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(8))
        }
        panelLayout.addView(header)

        // Chat messages area
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val messagesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            id = View.generateViewId()
        }
        scrollView.addView(messagesContainer)
        panelLayout.addView(scrollView)

        // Welcome message
        addMessage(messagesContainer, "ai", "Hey! Kya kaam hai? 😊")

        // Input area
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }

        val input = EditText(this).apply {
            hint = "Type a message..."
            setTextColor(TEXT_COLOR)
            setHintTextColor(0x66E2E8F0.toInt())
            inputType = InputType.TYPE_CLASS_TEXT
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(0x1AE2E8F0.toInt())
                setStroke(dp(1), 0x3322D3EE.toInt())
            }
            setPadding(dp(16), dp(8), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sendBtn = TextView(this).apply {
            text = "→"
            setTextColor(Color.BLACK)
            textSize = 18f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ACCENT_COLOR)
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(8)
            }
        }

        inputRow.addView(input)
        inputRow.addView(sendBtn)
        panelLayout.addView(inputRow)

        // Send message
        fun sendMessage() {
            val msg = input.text.toString().trim()
            if (msg.isEmpty()) return
            input.text.clear()
            addMessage(messagesContainer, "user", msg)
            scheduleAutoCollapse()

            // Send to Brain
            scope.launch {
                try {
                    val config = JarvisConfig(applicationContext)
                    val api = JarvisApiClient(config)
                    val response = api.sendChatMessage(msg)
                    val reply = response.optString("reply", response.optString("content", "Sorry, kuch gadbad ho gayi."))
                    launch(Dispatchers.Main) {
                        addMessage(messagesContainer, "ai", reply)
                        scheduleAutoCollapse()
                    }
                } catch (e: Exception) {
                    launch(Dispatchers.Main) {
                        addMessage(messagesContainer, "ai", "Error: ${e.message}")
                        scheduleAutoCollapse()
                    }
                }
            }
        }

        sendBtn.setOnClickListener { sendMessage() }
        input.setOnEditorActionListener { _, _, _ -> sendMessage(); true }

        chatPanel = panelLayout
        panelParams = WindowManager.LayoutParams(
            dp(PANEL_WIDTH_DP),
            dp(PANEL_HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(80)
        }
    }

    private fun togglePanel() {
        if (expanded) {
            collapsePanel()
        } else {
            expandPanel()
        }
    }

    private fun expandPanel() {
        expanded = true
        try {
            windowManager.addView(chatPanel, panelParams)
            // Animate scale
            chatPanel.scaleX = 0.8f
            chatPanel.scaleY = 0.8f
            chatPanel.alpha = 0f
            chatPanel.animate()
                .scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(250)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        } catch (e: Exception) { /* already added */ }
        scheduleAutoCollapse()
    }

    private fun collapsePanel() {
        expanded = false
        cancelAutoCollapse()
        chatPanel.animate()
            .scaleX(0.8f).scaleY(0.8f).alpha(0f)
            .setDuration(200)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                try { windowManager.removeView(chatPanel) } catch (e: Exception) {}
            }
            .start()
    }

    private fun scheduleAutoCollapse() {
        cancelAutoCollapse()
        autoCollapseRunnable = Runnable { collapsePanel() }
        handler.postDelayed(autoCollapseRunnable!!, AUTO_COLLAPSE_MS)
    }

    private fun cancelAutoCollapse() {
        autoCollapseRunnable?.let { handler.removeCallbacks(it) }
        autoCollapseRunnable = null
    }

    private fun addMessage(container: LinearLayout, role: String, text: String) {
        val msgView = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(TEXT_COLOR)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                if (role == "user") {
                    setColor(0x2222D3EE.toInt())
                } else {
                    setColor(0x1AE2E8F0.toInt())
                }
            }
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (role == "user") Gravity.END else Gravity.START
            topMargin = dp(4)
            bottomMargin = dp(4)
            if (role == "user") marginStart = dp(40) else marginEnd = dp(40)
        }
        container.addView(msgView, lp)

        // Scroll to bottom
        (container.parent as? ScrollView)?.post {
            (container.parent as ScrollView).fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    override fun onDestroy() {
        super.onDestroy()
        cancelAutoCollapse()
        scope.cancel()
        try { windowManager.removeView(chatPanel) } catch (e: Exception) {}
        // Bubble container is a child view — find and remove
        // The bubble is stored in bubbleView's parent
        try {
            val parent = bubbleView.parent as? View
            parent?.let { windowManager.removeView(it) }
        } catch (e: Exception) {}
    }
}
