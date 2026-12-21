package com.jarvis.agent.service

import android.Manifest
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import com.jarvis.agent.commandActionOutcome
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.persona.MarcusPersonaEngine
import com.jarvis.agent.service.island.DynamicIslandPositionManager
import com.jarvis.agent.service.island.IntentRouter
import com.jarvis.agent.service.island.JarvisOrchestrator
import com.jarvis.agent.service.island.ProactiveVoicePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** Unified Dynamic Island presentation/session states. */
enum class DynamicIslandState {
    IDLE, WAKE_DETECTED, EXPANDING, LISTENING, THINKING, SPEAKING,
    EXECUTING, WAITING, RESULT, ERROR, COLLAPSING
}

/**
 * Project Marcus — top-anchored Dynamic Island overlay (v3.7.6 redesign).
 *
 * Three shapes, one morphing window:
 *
 *  - **DOT** (default): a single glowing point resting at the top edge.
 *  - **CAPSULE**: iPhone/Spotify-nudge proportion (≈126×38dp) with the Marcus
 *    artwork on the left, a short state word, and ONE control on the right:
 *    a mic (tap = global mute toggle) that becomes a stop square while Marcus
 *    is speaking (tap = silence). Tap the dot or say the wake word to form the
 *    capsule and start listening; 5s without speech folds it back to the dot.
 *  - **EXPANDED**: swipe DOWN on the island to open the clean agent panel —
 *    aura orb, live transcript / answer / approval buttons only (no Talk
 *    button, no hint copy, no chip strip). Tapping the panel folds it to the dot.
 *
 * Voice honesty: wake listening uses `SpeechRecognizer` partial results in a
 * user-started foreground-service session. SpeechRecognizer offers **no**
 * guaranteed always-on background hotword detection; it requires the island
 * session the user started (visible dot/capsule + system mic indicator), and
 * every restart is visible in the capsule state. There is no hidden recording.
 */
class FloatingChatHeadService : Service() {

    private enum class IslandMode { DOT, CAPSULE, EXPANDED }
    private enum class ListenMode { NONE, ONE_SHOT, WAKE }

    private lateinit var windowManager: WindowManager
    private lateinit var rootView: FrameLayout
    private lateinit var capsule: LinearLayout
    private lateinit var dotView: DotView
    private lateinit var auraOrb: AuraOrbView
    private lateinit var compactRow: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var detailText: TextView
    private lateinit var approvalRow: LinearLayout
    private lateinit var capsuleLabel: TextView
    private lateinit var controlIcon: ControlIconView
    private lateinit var pillArt: ImageView
    private lateinit var approveButton: TextView
    private lateinit var cancelButton: TextView
    private lateinit var windowParams: WindowManager.LayoutParams
    private lateinit var themeConfig: MarcusConfig
    private val orchestrator by lazy { JarvisOrchestrator(applicationContext) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var morphAnimator: ValueAnimator? = null
    private var liveRadiusDp = DynamicIslandPositionManager.DOT_WINDOW_DP / 2f
    private var expandStartedMs = 0L

    private var geometry: DynamicIslandPositionManager.CollectedGeometry? = null
    private var uiState = DynamicIslandState.IDLE
    private var islandMode = IslandMode.DOT
    private var busy = false

    /** Measured distance between the screen top and the overlay frame origin. */
    private var topOriginOffsetPx = 0

    private var listenMode = ListenMode.NONE
    private var wakeSessionActive = false
    private var voiceSessionActive = false
    private var lastIslandActivityMs = 0L
    private var followUpSpokenThisSession = false
    private var sessionUnresolved = false

    private var latestEntryId: String? = null
    private var latestOutcome: CommandOutcome? = null
    private var confirmArmed = false
    private var confirmApprove = true

    /** Swipe-down to expand / tap to talk gesture tracking. */
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownMs = 0L
    private var gestureConsumed = false
    private var lastWakeHandledMs = 0L

    /** While speaking the panel never folds; this re-checks in case TTS callbacks fail. */
    private val speakingFallbackRunnable = Runnable {
        if (uiState == DynamicIslandState.SPEAKING && !MarcusVoiceEngine.isSpeaking()) {
            onSpeakingChanged(false)
        }
    }

    /** Idle-in-expanded/capsule guard: 5s without activity folds back to the dot. */
    private val idleCheckRunnable = object : Runnable {
        override fun run() {
            if (islandMode == IslandMode.DOT) return
            val approvalVisible = ::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE
            val active = uiState == DynamicIslandState.SPEAKING ||
                (isMuted() && islandMode == IslandMode.CAPSULE) ||
                uiState == DynamicIslandState.THINKING ||
                uiState == DynamicIslandState.EXECUTING ||
                uiState == DynamicIslandState.EXPANDING ||
                uiState == DynamicIslandState.COLLAPSING ||
                MarcusVoiceEngine.isSpeaking() ||
                busy ||
                listenMode == ListenMode.ONE_SHOT
            if (!approvalVisible && !active && SystemClock.uptimeMillis() - lastIslandActivityMs > SILENCE_TO_DOT_MS) {
                goDot()
                return
            }
            handler.postDelayed(this, 600)
        }
    }

    /** 5s of one-shot listening with nothing said → back to the resting dot. */
    private val silenceDotRunnable = Runnable {
        if (islandMode == IslandMode.DOT) return@Runnable
        if (listenMode == ListenMode.ONE_SHOT && uiState == DynamicIslandState.LISTENING) {
            stopListeningInternal()
            MarcusLogStore.append("Island: 5s silence → back to dot")
            goDot()
        }
    }
    private val silenceFollowUpRunnable = Runnable { fireSilenceFollowUp() }
    private var wakePromptRunnable: Runnable? = null
    private var wakeFailureCount = 0

    /** Exponential backoff so a recognizer that keeps failing cannot busy-loop the battery. */
    private fun wakeBackoffMs(): Long =
        minOf(500L * (1L shl wakeFailureCount.coerceAtMost(6)), 30_000L)

    private val wakeRestartRunnable = Runnable {
        if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
            handler.postDelayed(
                {
                    if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                        startWakeRecognizer()
                    }
                },
                wakeBackoffMs()
            )
            wakeFailureCount++
        }
    }

    companion object {
        private const val CHANNEL_ID = "jarvis_floating_pill_channel"
        private const val NOTIFICATION_ID = 142
        const val ACTION_STOP = "com.jarvis.agent.STOP_FLOATING_PILL"
        const val ACTION_RECALIBRATE = "com.jarvis.agent.DYNAMIC_ISLAND_RECALIBRATE"
        const val ACTION_SET_WAKE = "com.jarvis.agent.DYNAMIC_ISLAND_SET_WAKE"
        const val ACTION_EMERGENCY_STOP = "com.jarvis.agent.DYNAMIC_ISLAND_EMERGENCY_STOP"
        const val ACTION_SHOW_MUTED = "com.jarvis.agent.DYNAMIC_ISLAND_SHOW_MUTED"
        const val EXTRA_WAKE_ENABLED = "wake_enabled"

        /** "5 second kuch nhi bolne pr wapas point ban jayega." */
        const val SILENCE_TO_DOT_MS = 5_000L

        private val IVORY = Color.rgb(236, 236, 236)
        private const val COMPACT_RADIUS_DP = 19f
        private const val EXPANDED_RADIUS_DP = 26f
        private const val CONTROL_ICON_DP = 32
        private const val MUTED_HOLD_MS = 6_000L
        private const val WAKE_PROMPT_DELAY_MS = 360L
        private const val WAKE_DEBOUNCE_MS = 1_500L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) {
                MarcusLogStore.append("Dynamic Island not started: overlay permission is missing")
                return false
            }
            return try {
                val intent = Intent(context, FloatingChatHeadService::class.java)
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                MarcusLogStore.append("Dynamic Island start rejected: ${e.message}")
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingChatHeadService::class.java))
        }

        /** Ask a running island to recompute its position (calibration slider). */
        fun recalibrate(context: Context) {
            if (!_running.value) return
            runCatching {
                context.startService(
                    Intent(context, FloatingChatHeadService::class.java).setAction(ACTION_RECALIBRATE)
                )
            }
        }

        fun setWakeListening(context: Context, enabled: Boolean) {
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, FloatingChatHeadService::class.java)
                        .setAction(ACTION_SET_WAKE)
                        .putExtra(EXTRA_WAKE_ENABLED, enabled)
                )
            }
        }

        fun emergencyStop(context: Context) {
            if (!_running.value) {
                MarcusVoiceEngine.stop(context.applicationContext)
                return
            }
            runCatching {
                context.startService(
                    Intent(context, FloatingChatHeadService::class.java).setAction(ACTION_EMERGENCY_STOP)
                )
            }
        }

        /** Reflect a settings-page mute on the island (hold the muted capsule). */
        fun showMuted(context: Context) {
            if (!_running.value) return
            runCatching {
                context.startService(
                    Intent(context, FloatingChatHeadService::class.java).setAction(ACTION_SHOW_MUTED)
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ExecutionStore.init(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        MarcusVoiceEngine.init(applicationContext)
        MarcusVoiceEngine.setSpeakingListener { speaking ->
            handler.post { onSpeakingChanged(speaking) }
        }
        themeConfig = MarcusConfig(applicationContext)
        try {
            geometry = DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
            topOriginOffsetPx = geometry?.windowTopOriginOffsetPx ?: 0
            buildIslandWindow()
            observeExecution()
            _running.value = true
            MarcusLogStore.append(
                "Dynamic Island geometry: strategy=${geometry?.geometry?.strategy} " +
                    "pillTop=${geometry?.geometry?.pillTopPx}px cutout=${geometry?.cutoutRect}"
            )
            if (themeConfig.islandWakeListening && !themeConfig.globalMicMuted) {
                wakeSessionActive = true
                startWakeRecognizer()
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Dynamic Island view failed: ${e.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECALIBRATE -> {
                refreshGeometry()
                applyPosition(animated = false)
                calibrateTopOrigin()
            }
            ACTION_SET_WAKE -> {
                val enabled = intent.getBooleanExtra(EXTRA_WAKE_ENABLED, false)
                themeConfig.islandWakeListening = enabled
                if (enabled && !themeConfig.globalMicMuted) {
                    wakeSessionActive = true
                    startWakeRecognizer()
                } else {
                    wakeSessionActive = false
                    if (listenMode == ListenMode.WAKE) stopListeningInternal()
                    updateCapsuleChrome()
                }
            }
            ACTION_EMERGENCY_STOP -> emergencyStopVoiceSession()
            ACTION_SHOW_MUTED -> {
                if (isMuted()) {
                    if (islandMode == IslandMode.DOT) setCapsule()
                    setUiState(DynamicIslandState.WAITING)
                    updateCapsuleChrome()
                    handler.removeCallbacks(muteHoldRunnable)
                    handler.postDelayed(muteHoldRunnable, MUTED_HOLD_MS)
                }
            }
        }
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::themeConfig.isInitialized && ::windowParams.isInitialized) {
            // Rotation / fold / resize: geometry must never go stale.
            refreshGeometry()
            applyPosition(animated = false)
            calibrateTopOrigin()
        }
    }

    // ------------------------------------------------------------------ views

    private fun buildIslandWindow() {
        val geo = geometry ?: DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
        geometry = geo

        rootView = FrameLayout(this).apply {
            setPadding(0, 0, 0, 0)
            contentDescription = "Marcus Dynamic Island. Tap to talk, swipe down to expand."
            setOnTouchListener(::handleIslandTouch)
        }

        // Aura glow behind the expanded panel.
        auraOrb = AuraOrbView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        rootView.addView(auraOrb)

        // Resting state: a single glowing point.
        dotView = DotView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.VISIBLE
        }
        rootView.addView(dotView)

        capsule = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = capsuleBackground()
            elevation = dp(6).toFloat()
            setPadding(dp(9), dp(6), dp(6), dp(6))
            visibility = View.GONE
        }

        compactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        // Rounded-square artwork thumbnail (Spotify-nudge slot).
        pillArt = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { rightMargin = dp(7) }
            setImageResource(R.drawable.marcus_logo)
            contentDescription = "Marcus"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(7).toFloat()
                setColor(Color.rgb(9, 9, 11))
            }
            clipToOutline = true
        }
        capsuleLabel = TextView(this).apply {
            text = "Marcus"
            textSize = 12f
            typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        controlIcon = ControlIconView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(CONTROL_ICON_DP), dp(CONTROL_ICON_DP))
            contentDescription = "Mute microphone"
            isClickable = true
            isFocusable = true
            setOnClickListener { onControlIconTapped() }
        }
        compactRow.addView(pillArt)
        compactRow.addView(
            capsuleLabel,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
        )
        compactRow.addView(controlIcon)
        capsule.addView(compactRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Expanded agent content: live transcript / answer / receipts (scrollable).
        detailScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
        }
        detailText = TextView(this).apply {
            textSize = 13f
            typeface = font(R.font.geist)
            setTextColor(Color.rgb(226, 226, 232))
            setLineSpacing(0f, 1.25f)
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }
        detailText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (islandMode == IslandMode.EXPANDED) fitDetailHeight()
            }
        })
        detailScroll.addView(detailText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        capsule.addView(detailScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        approvalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        approveButton = pillButton("Approve", primary = true).apply {
            setOnClickListener { onApproveClicked() }
            setOnTouchListener(buttonPressFeedback())
        }
        cancelButton = pillButton("Cancel").apply {
            setOnClickListener { onCancelClicked() }
            setOnTouchListener(buttonPressFeedback())
        }
        addRowButtons(approvalRow, listOf(approveButton, cancelButton))
        capsule.addView(approvalRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        rootView.addView(
            capsule,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        windowParams = windowParamsFor(geo.geometry.dotWindowPx, geo.geometry.dotWindowPx, currentWindowY(geo.geometry.dotWindowPx))
        windowManager.addView(rootView, windowParams)
        observeInsets()
        updateCapsuleChrome()
        applyModeChrome(animated = false)
        // Verify where the platform actually placed the frame (some OEMs/older
        // releases drop overlays below the status bar) and compensate once.
        rootView.postDelayed({ calibrateTopOrigin() }, 80)
    }

    private fun addRowButtons(row: LinearLayout, buttons: List<TextView>) {
        buttons.forEachIndexed { index, button ->
            row.addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) leftMargin = dp(6)
            })
        }
    }

    /**
     * Spotify-style capsule: near-solid OLED black (#09090b) with only a faint
     * top gloss and a hairline light border — no coloured neon stroke. When the
     * capsule expands the fill turns slightly translucent and the hairline picks
     * up the Marcus-green aura so [AuraOrbView] glows through from behind.
     */
    private fun capsuleBackground(radiusDp: Float = liveRadiusDp): android.graphics.drawable.Drawable {
        val expandedLook = islandMode == IslandMode.EXPANDED
        val black = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (expandedLook) {
                intArrayOf(Color.argb(226, 17, 17, 21), Color.argb(232, 7, 7, 10))
            } else {
                intArrayOf(Color.argb(252, 20, 20, 24), Color.argb(252, 9, 9, 11))
            }
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp.toInt()).toFloat() + (radiusDp % 1f) * resources.displayMetrics.density
            setStroke(
                dp(1),
                if (expandedLook) Color.argb(96, 3, 236, 93) else Color.argb(38, 255, 255, 255)
            )
        }
        val gloss = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(30, 255, 255, 255), Color.argb(0, 255, 255, 255))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp.toInt()).toFloat() + (radiusDp % 1f) * resources.displayMetrics.density
        }
        return LayerDrawable(arrayOf(black, gloss))
    }

    private fun secondaryChipBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(17).toFloat()
        setColor(Color.rgb(26, 26, 31))
        setStroke(dp(1), Color.argb(30, 255, 255, 255))
    }

    /** Tactile press feedback for capsule buttons (scale + dim, no ripple needed). */
    private fun buttonPressFeedback(): View.OnTouchListener = View.OnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).alpha(0.82f).setDuration(70).start()
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
        }
        false
    }

    private fun pillButton(text: String, primary: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 12f
        typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
        letterSpacing = 0.01f
        setTextColor(if (primary) Color.rgb(4, 14, 7) else IVORY)
        background = if (primary) {
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                Color.rgb(46, 255, 128), Color.rgb(3, 236, 93)
            )).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.argb(120, 210, 255, 228))
            }
        } else {
            secondaryChipBackground()
        }
        setPadding(dp(14), dp(10), dp(14), dp(10))
        minHeight = dp(40)
        isClickable = true
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    // ------------------------------------------------------------------ gestures

    /**
     * Tap = talk (dot/capsule) or fold (expanded); swipe DOWN = open the clean
     * expanded agent panel. The mic/stop control is a real child view with its own
     * click listener, so its taps never reach this handler.
     */
    private fun handleIslandTouch(view: View, event: MotionEvent): Boolean {
        // The right-hand control is a real clickable child. Returning false on
        // DOWN lets Android deliver the tap to it instead of treating the press
        // as an island tap (previous bug: mute tap also ran onIslandTapped).
        if (event.actionMasked == MotionEvent.ACTION_DOWN && isControlIconHit(event.rawX, event.rawY)) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = event.rawX
                touchDownY = event.rawY
                touchDownMs = SystemClock.uptimeMillis()
                gestureConsumed = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureConsumed && event.rawY - touchDownY > dp(36)) {
                    gestureConsumed = true
                    if (islandMode != IslandMode.EXPANDED) {
                        handler.post { expandIsland() }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!gestureConsumed) {
                    val dx = abs(event.rawX - touchDownX)
                    val dy = abs(event.rawY - touchDownY)
                    val dt = SystemClock.uptimeMillis() - touchDownMs
                    if (dx < dp(18) && dy < dp(18) && dt < 400) {
                        onIslandTapped()
                    }
                }
                gestureConsumed = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                gestureConsumed = false
                return true
            }
        }
        return true
    }

    /** True when the press landed on the mic/stop control inside the capsule. */
    private fun isControlIconHit(rawX: Float, rawY: Float): Boolean {
        if (!::controlIcon.isInitialized || islandMode != IslandMode.CAPSULE) return false
        if (controlIcon.visibility != View.VISIBLE) return false
        val location = IntArray(2)
        controlIcon.getLocationOnScreen(location)
        val slop = dp(8)
        val left = location[0] - slop
        val top = location[1] - slop
        val right = location[0] + controlIcon.width + slop
        val bottom = location[1] + controlIcon.height + slop
        return rawX >= left && rawX <= right && rawY >= top && rawY <= bottom
    }

    private fun onIslandTapped() {
        lastIslandActivityMs = SystemClock.uptimeMillis()
        when (islandMode) {
            IslandMode.DOT -> beginVoiceSession()
            IslandMode.CAPSULE -> {
                when {
                    MarcusVoiceEngine.isSpeaking() -> stopSpeaking()
                    isMuted() -> {
                        setUiState(DynamicIslandState.WAITING)
                        updateCapsuleChrome()
                        goDot()
                    }
                    else -> beginVoiceSession()
                }
            }
            IslandMode.EXPANDED -> {
                val approvalVisible = approvalRow.visibility == View.VISIBLE
                if (!approvalVisible) goDot()
            }
        }
    }

    /** Right-side control: mic (tap = mute toggle) or stop square while speaking. */
    private fun onControlIconTapped() {
        lastIslandActivityMs = SystemClock.uptimeMillis()
        when {
            MarcusVoiceEngine.isSpeaking() -> stopSpeaking()
            isMuted() -> {
                toggleGlobalMute()
                if (!isMuted()) beginVoiceSession()
            }
            else -> toggleGlobalMute()
        }
    }

    /** Stop button: silence Marcus now and end the listening turn. */
    private fun stopSpeaking() {
        wakePromptRunnable?.let { handler.removeCallbacks(it) }
        wakePromptRunnable = null
        voiceSessionActive = false
        sessionUnresolved = false
        cancelSilenceFollowUp()
        handler.removeCallbacks(speakingFallbackRunnable)
        MarcusVoiceEngine.stop(applicationContext)
        // Engine stop() may be a no-op when already quiet; never leave the
        // island stuck in SPEAKING with a stop square after the user silenced it.
        if (uiState == DynamicIslandState.SPEAKING) {
            uiState = if (islandMode == IslandMode.EXPANDED) DynamicIslandState.RESULT else DynamicIslandState.WAITING
        }
        onSpeakingChanged(false)
        updateCapsuleChrome()
        MarcusLogStore.append("Island: speech stopped by user")
    }

    // ------------------------------------------------------------- expanded refit

    /** Caps the detail area so long receipts scroll instead of stretching the pill. */
    private fun fitDetailHeight() {
        if (!::detailScroll.isInitialized || !::detailText.isInitialized) return
        val geo = geometry
        val expandedWidthPx = geo?.geometry?.expandedWidthPx ?: dp(320)
        val textWidthPx = (expandedWidthPx - dp(14) * 2 - dp(6)).coerceAtLeast(dp(140))
        detailText.measure(
            View.MeasureSpec.makeMeasureSpec(textWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentPx = detailText.measuredHeight + detailText.paddingTop + detailText.paddingBottom
        val maxPx = dp(190)
        val capped = contentPx.coerceIn(dp(1), maxPx)
        val lp = detailScroll.layoutParams
        val changed = lp.height != capped
        if (changed) {
            lp.height = capped
            detailScroll.layoutParams = lp
        }
        if (islandMode == IslandMode.EXPANDED) {
            detailScroll.scrollTo(0, 0)
            if (changed) refitExpandedWindow()
        }
    }

    /** Re-measures and softly morphs the expanded window after content changes. */
    private fun refitExpandedWindow() {
        if (islandMode != IslandMode.EXPANDED || busy || !::rootView.isInitialized || !::windowParams.isInitialized) return
        if (SystemClock.uptimeMillis() - expandStartedMs < 400L) return
        val geo = geometry ?: return
        handler.post {
            if (islandMode != IslandMode.EXPANDED || !::rootView.isInitialized) return@post
            val targetHeight = measureExpandedHeight()
            if (abs(targetHeight - windowParams.height) > dp(4)) {
                val targetY = currentWindowY(targetHeight, pinTop = true)
                morphTo(geo.geometry.expandedWidthPx, targetHeight, targetY, DecelerateInterpolator(1.6f), 200)
            }
        }
    }

    private fun windowParamsFor(widthPx: Int, heightPx: Int, yPx: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = yPx
            // Draw into the camera/status-bar region where the OEM honours it.
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                // The overlay positions itself against the physical screen; platform
                // system-bar/cutout fitting would otherwise start the frame BELOW the
                // status bar (the "pill sits too low" bug).
                runCatching {
                    setFitInsetsTypes(0)
                    setFitInsetsIgnoringVisibility(true)
                }
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    // ------------------------------------------------------------- positioning

    private fun refreshGeometry() {
        geometry = DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
    }

    /**
     * Window frame top for a frame of [heightPx].
     *
     * DOT and CAPSULE are centred on the same anchor as the old capsule, so the
     * resting point expands outward into the capsule. The EXPANDED panel pins its
     * top to the compact capsule's top and grows downward (swipe-down feel),
     * instead of being centred vertically (which pushed the header off-screen).
     */
    private fun currentWindowY(heightPx: Int, pinTop: Boolean = false): Int {
        val geo = geometry ?: return windowParams.y
        val g = geo.geometry
        return if (pinTop) {
            val compactTop = g.anchorCenterYPx - dp(DynamicIslandPositionManager.PILL_HEIGHT_DP.roundToInt()) / 2
            compactTop - topOriginOffsetPx
        } else {
            DynamicIslandPositionManager.windowYForHeight(g.anchorCenterYPx, heightPx, topOriginOffsetPx)
        }
    }

    /**
     * Measures where the platform actually placed the overlay frame. Some OEMs
     * drop overlays below the status bar even with FLAG_LAYOUT_NO_LIMITS; the
     * measured frame-origin offset is folded into [topOriginOffsetPx] (bounded by
     * the status-bar height) so the point/capsule sit right at the top edge.
     */
    private fun calibrateTopOrigin() {
        if (!::rootView.isInitialized || !::windowParams.isInitialized) return
        val geo = geometry ?: return
        if (rootView.height <= 0 || windowParams.height <= 0) return
        val loc = IntArray(2)
        rootView.getLocationOnScreen(loc)
        val requestedY = currentWindowY(windowParams.height, pinTop = islandMode == IslandMode.EXPANDED)
        val measured = (loc[1] - requestedY).coerceIn(0, geo.statusTopInsetPx + dp(4))
        if (abs(measured - topOriginOffsetPx) > dp(1)) {
            topOriginOffsetPx = measured
            MarcusLogStore.append("Island top-origin refined: +${measured}px (requested ${requestedY}px, actual ${loc[1]}px)")
            applyPosition(animated = false)
        }
    }

    /** Apply the current mode's window size at the shared anchor, without animation. */
    private fun applyPosition(animated: Boolean) {
        if (!::windowParams.isInitialized || !::rootView.isInitialized) return
        val geo = geometry ?: return
        val targetWidth: Int
        val targetHeight: Int
        when (islandMode) {
            IslandMode.DOT -> {
                targetWidth = geo.geometry.dotWindowPx
                targetHeight = geo.geometry.dotWindowPx
            }
            IslandMode.CAPSULE -> {
                targetWidth = geo.geometry.compactWidthPx
                targetHeight = measureCompactHeight()
            }
            IslandMode.EXPANDED -> {
                targetWidth = geo.geometry.expandedWidthPx
                targetHeight = measureExpandedHeight()
            }
        }
        val targetY = currentWindowY(targetHeight, pinTop = islandMode == IslandMode.EXPANDED)
        if (!animated) {
            windowParams.width = targetWidth
            windowParams.height = targetHeight
            windowParams.y = targetY
            liveRadiusDp = radiusFor(islandMode)
            if (::capsule.isInitialized) capsule.background = capsuleBackground(liveRadiusDp)
            runCatching { windowManager.updateViewLayout(rootView, windowParams) }
        } else {
            morphTo(targetWidth, targetHeight, targetY)
        }
    }

    private fun observeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, windowInsets ->
            val cutout = windowInsets.displayCutout
            val rects = cutout?.boundingRects?.map {
                DynamicIslandPositionManager.IslandRect(it.left, it.top, it.right, it.bottom)
            }.orEmpty()
            val geo = geometry
            if (geo != null && rects.isNotEmpty()) {
                val width = geo.displayWidthPx
                val height = geo.displayHeightPx
                val selected = DynamicIslandPositionManager.selectTopCenteredCutout(rects, width, height)
                if (selected != null && selected != geo.cutoutRect) {
                    val refreshed = DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
                    geometry = refreshed
                    applyPosition(animated = false)
                }
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    // ------------------------------------------------------------------- morph

    private fun radiusFor(mode: IslandMode): Float = when (mode) {
        IslandMode.DOT -> DynamicIslandPositionManager.DOT_WINDOW_DP / 2f
        IslandMode.CAPSULE -> COMPACT_RADIUS_DP
        IslandMode.EXPANDED -> EXPANDED_RADIUS_DP
    }

    private fun morphTo(
        targetWidthPx: Int,
        targetHeightPx: Int,
        targetYPx: Int,
        interpolator: Interpolator = OvershootInterpolator(0.72f),
        durationMs: Long = 320
    ) {
        val startWidth = windowParams.width.coerceAtLeast(1)
        val startHeight = if (windowParams.height > 0) windowParams.height else rootView.measuredHeight.coerceAtLeast(1)
        val startY = windowParams.y
        val fromRadius = liveRadiusDp
        val toRadius = radiusFor(islandMode)
        morphAnimator?.cancel()
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            this.interpolator = interpolator
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                val rawProgress = animator.animatedFraction.coerceIn(0f, 1f)
                windowParams.width = (startWidth + (targetWidthPx - startWidth) * fraction).roundToInt()
                windowParams.height = (startHeight + (targetHeightPx - startHeight) * fraction).roundToInt()
                windowParams.y = (startY + (targetYPx - startY) * fraction).roundToInt()
                runCatching { windowManager.updateViewLayout(rootView, windowParams) }
                liveRadiusDp = fromRadius + (toRadius - fromRadius) * rawProgress
                if (::capsule.isInitialized) {
                    capsule.background = capsuleBackground(liveRadiusDp)
                }
                if (::auraOrb.isInitialized) {
                    auraOrb.insetDp = if (islandMode == IslandMode.EXPANDED) {
                        (EXPANDED_RADIUS_DP - liveRadiusDp).coerceIn(0f, 6f)
                    } else {
                        0f
                    }
                    auraOrb.invalidate()
                }
            }
            start()
        }
    }

    private fun measureCompactHeight(): Int {
        val widthPx = geometry?.geometry?.compactWidthPx ?: windowParams.width
        rootView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val minHeight = dp(DynamicIslandPositionManager.PILL_HEIGHT_DP.roundToInt())
        return rootView.measuredHeight.coerceAtLeast(minHeight)
    }

    private fun measureExpandedHeight(): Int {
        val widthPx = geometry?.geometry?.expandedWidthPx ?: windowParams.width
        rootView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return rootView.measuredHeight.coerceAtLeast(dp(56))
    }

    // ------------------------------------------------------------------- modes

    /**
     * Applies visibility, padding, background and window size for the current
     * mode. Shared by the initial DOT state and every transition.
     */
    private fun applyModeChrome(animated: Boolean) {
        if (!::capsule.isInitialized || !::dotView.isInitialized) return
        val geo = geometry ?: return
        val expandedLook = islandMode == IslandMode.EXPANDED
        when (islandMode) {
            IslandMode.DOT -> {
                capsule.visibility = View.GONE
                dotView.visibility = View.VISIBLE
                dotView.setAlert(uiState == DynamicIslandState.ERROR)
                if (::auraOrb.isInitialized) {
                    auraOrb.visibility = View.GONE
                    auraOrb.stopAura()
                }
                detailScroll.visibility = View.GONE
                approvalRow.visibility = View.GONE
            }
            IslandMode.CAPSULE -> {
                dotView.visibility = View.GONE
                capsule.visibility = View.VISIBLE
                capsule.setPadding(dp(9), dp(3), dp(4), dp(3))
                capsule.background = capsuleBackground(if (animated) liveRadiusDp else COMPACT_RADIUS_DP)
                compactRow.visibility = View.VISIBLE
                detailScroll.visibility = View.GONE
                approvalRow.visibility = View.GONE
                if (::auraOrb.isInitialized) {
                    auraOrb.visibility = View.GONE
                    auraOrb.stopAura()
                }
                updateCapsuleChrome()
            }
            IslandMode.EXPANDED -> {
                dotView.visibility = View.GONE
                capsule.visibility = View.VISIBLE
                capsule.setPadding(dp(14), dp(14), dp(14), dp(14))
                capsule.background = capsuleBackground(if (animated) liveRadiusDp else EXPANDED_RADIUS_DP)
                compactRow.visibility = View.GONE
                detailScroll.visibility = if (detailText.text.isNotBlank()) View.VISIBLE else View.GONE
                if (::auraOrb.isInitialized) {
                    auraOrb.visibility = View.VISIBLE
                    auraOrb.alpha = if (animated) 0f else 1f
                    auraOrb.burst = 1f
                    auraOrb.startAura()
                    auraOrb.animate().alpha(1f).setDuration(420).start()
                }
            }
        }
        val targetWidth = when (islandMode) {
            IslandMode.DOT -> geo.geometry.dotWindowPx
            IslandMode.CAPSULE -> geo.geometry.compactWidthPx
            IslandMode.EXPANDED -> geo.geometry.expandedWidthPx
        }
        val targetHeight = when (islandMode) {
            IslandMode.DOT -> geo.geometry.dotWindowPx
            IslandMode.CAPSULE -> measureCompactHeight()
            IslandMode.EXPANDED -> measureExpandedHeight()
        }
        val targetY = currentWindowY(targetHeight, pinTop = islandMode == IslandMode.EXPANDED)
        if (animated) {
            morphTo(targetWidth, targetHeight, targetY)
        } else {
            windowParams.width = targetWidth
            windowParams.height = targetHeight
            windowParams.y = targetY
            liveRadiusDp = radiusFor(islandMode)
            if (::capsule.isInitialized) capsule.background = capsuleBackground(liveRadiusDp)
            runCatching { windowManager.updateViewLayout(rootView, windowParams) }
        }
        if (expandedLook) scheduleIdleCheck() else cancelIdleCheck()
    }

    /** DOT → CAPSULE, without starting listening (callers decide). */
    private fun setCapsule() {
        if (islandMode == IslandMode.CAPSULE) return
        if (islandMode == IslandMode.EXPANDED) {
            detailText.text = ""
            confirmArmed = false
        }
        islandMode = IslandMode.CAPSULE
        lastIslandActivityMs = SystemClock.uptimeMillis()
        applyModeChrome(animated = true)
    }

    /** Opens the clean expanded agent panel (swipe down / approval needs it). */
    private fun expandIsland() {
        if (islandMode == IslandMode.EXPANDED) return
        val pendingApproval = latestOutcome?.state == CommandState.APPROVAL ||
            latestOutcome?.state == CommandState.QUEUED
        islandMode = IslandMode.EXPANDED
        expandStartedMs = SystemClock.uptimeMillis()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        handler.removeCallbacks(silenceDotRunnable)
        if (!pendingApproval) {
            // Clean slate: the panel shows only the current turn.
            detailText.text = ""
            detailScroll.visibility = View.GONE
        }
        applyModeChrome(animated = true)
        updateApprovalRow(latestOutcome)
        if (detailText.text.isNotBlank()) detailScroll.visibility = View.VISIBLE
        fitDetailHeight()
        // Expanded = full agent mode: start listening right away unless muted or
        // already speaking/thinking (then the normal flow continues).
        when {
            isMuted() -> setUiState(DynamicIslandState.WAITING)
            MarcusVoiceEngine.isSpeaking() -> setUiState(DynamicIslandState.SPEAKING)
            uiState == DynamicIslandState.THINKING || uiState == DynamicIslandState.EXECUTING -> Unit
            else -> beginVoiceSession()
        }
        scheduleIdleCheck()
    }

    /** Everything folds back into the resting dot. */
    private fun goDot() {
        cancelSilenceDot()
        wakePromptRunnable?.let { handler.removeCallbacks(it) }
        wakePromptRunnable = null
        cancelIdleCheck()
        handler.removeCallbacks(speakingFallbackRunnable)
        cancelSilenceFollowUp()
        if (listenMode == ListenMode.ONE_SHOT) stopListeningInternal()
        voiceSessionActive = false
        sessionUnresolved = false
        confirmArmed = false
        if (islandMode == IslandMode.DOT) {
            applyModeChrome(animated = false)
            if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                handler.postDelayed(wakeRestartRunnable, 250)
            }
            return
        }
        islandMode = IslandMode.DOT
        uiState = DynamicIslandState.IDLE
        detailText.text = ""
        detailScroll.visibility = View.GONE
        approvalRow.visibility = View.GONE
        applyModeChrome(animated = true)
        if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
            handler.postDelayed(wakeRestartRunnable, 250)
        }
    }

    // -------------------------------------------------------------------- state

    private fun cancelSilenceDot() {
        handler.removeCallbacks(silenceDotRunnable)
    }

    private fun cancelIdleCheck() {
        handler.removeCallbacks(idleCheckRunnable)
    }

    private fun scheduleIdleCheck() {
        handler.removeCallbacks(idleCheckRunnable)
        if (islandMode != IslandMode.DOT) handler.postDelayed(idleCheckRunnable, 600)
    }

    private fun setUiState(state: DynamicIslandState) {
        lastIslandActivityMs = SystemClock.uptimeMillis()
        uiState = state
        if (::dotView.isInitialized) dotView.setAlert(state == DynamicIslandState.ERROR)
        if (::auraOrb.isInitialized) {
            auraOrb.setAuraMode(
                when (state) {
                    DynamicIslandState.LISTENING, DynamicIslandState.WAKE_DETECTED -> AuraOrbView.AuraMode.LISTENING
                    DynamicIslandState.SPEAKING -> AuraOrbView.AuraMode.SPEAKING
                    DynamicIslandState.THINKING, DynamicIslandState.EXECUTING -> AuraOrbView.AuraMode.THINKING
                    DynamicIslandState.ERROR -> AuraOrbView.AuraMode.ERROR
                    else -> AuraOrbView.AuraMode.IDLE
                }
            )
        }
        updateCapsuleChrome()
        if (state != DynamicIslandState.LISTENING) cancelSilenceDot()
        if (islandMode != IslandMode.DOT) scheduleIdleCheck()
    }

    /** Syncs the compact-right control (mic / stop square) and the short label. */
    private fun updateCapsuleChrome() {
        if (!::controlIcon.isInitialized || !::capsuleLabel.isInitialized) return
        val speaking = MarcusVoiceEngine.isSpeaking()
        controlIcon.icon = when {
            speaking -> ControlIconView.Icon.STOP
            isMuted() -> ControlIconView.Icon.MIC_MUTED
            else -> ControlIconView.Icon.MIC
        }
        controlIcon.active = uiState == DynamicIslandState.LISTENING ||
            uiState == DynamicIslandState.WAKE_DETECTED ||
            uiState == DynamicIslandState.SPEAKING
        controlIcon.contentDescription = when (controlIcon.icon) {
            ControlIconView.Icon.STOP -> "Stop speaking"
            ControlIconView.Icon.MIC_MUTED -> "Unmute microphone"
            ControlIconView.Icon.MIC -> "Mute microphone"
        }
        capsuleLabel.text = when {
            speaking -> "Speak"
            isMuted() -> "Muted"
            uiState == DynamicIslandState.LISTENING || uiState == DynamicIslandState.WAKE_DETECTED -> "Listen"
            uiState == DynamicIslandState.THINKING || uiState == DynamicIslandState.EXECUTING -> "Think"
            uiState == DynamicIslandState.ERROR -> "Error"
            else -> "Marcus"
        }
    }

    private fun isMuted(): Boolean = themeConfig.globalMicMuted

    // --------------------------------------------------------------- voice core

    private fun beginVoiceSession() {
        if (busy) return
        if (isMuted()) {
            if (islandMode == IslandMode.DOT) setCapsule()
            setUiState(DynamicIslandState.WAITING)
            updateCapsuleChrome()
            scheduleIdleCheck()
            return
        }
        if (islandMode == IslandMode.DOT) setCapsule()
        cancelSilenceDot()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        voiceSessionActive = true
        followUpSpokenThisSession = false
        sessionUnresolved = true
        if (islandMode == IslandMode.EXPANDED && detailText.text.isNotBlank() && uiState != DynamicIslandState.RESULT && uiState != DynamicIslandState.ERROR) {
            detailText.text = ""
        }
        startOneShotRecognizer()
    }

    private fun startOneShotRecognizer() {
        if (!hasMicPermission()) {
            MarcusLogStore.append("Island: microphone permission missing")
            voiceSessionActive = false
            goDot()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            MarcusLogStore.append("Island: voice recognition unavailable on this device")
            voiceSessionActive = false
            goDot()
            return
        }
        stopListeningInternal()
        listenMode = ListenMode.ONE_SHOT
        setUiState(DynamicIslandState.LISTENING)
        scheduleSilenceDot()
        scheduleSilenceFollowUp()
        createRecognizer(wakeMode = false)
    }

    private fun scheduleSilenceDot() {
        cancelSilenceDot()
        if (islandMode != IslandMode.DOT && listenMode == ListenMode.ONE_SHOT) {
            handler.postDelayed(silenceDotRunnable, SILENCE_TO_DOT_MS)
        }
    }

    private fun startWakeRecognizer() {
        if (!wakeSessionActive || isMuted()) return
        if (!hasMicPermission() || !SpeechRecognizer.isRecognitionAvailable(this)) {
            MarcusLogStore.append("Island: wake listening stopped — microphone permission or recognizer unavailable")
            wakeSessionActive = false
            themeConfig.islandWakeListening = false
            updateCapsuleChrome()
            return
        }
        stopListeningInternal()
        listenMode = ListenMode.WAKE
        setUiState(DynamicIslandState.LISTENING)
        scheduleSilenceFollowUp()
        createRecognizer(wakeMode = true)
    }

    private fun createRecognizer(wakeMode: Boolean) {
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { wakeFailureCount = 0 }

                    override fun onBeginningOfSpeech() {
                        scheduleSilenceDot()
                        cancelSilenceFollowUp()
                        lastIslandActivityMs = SystemClock.uptimeMillis()
                        if (islandMode == IslandMode.EXPANDED && detailText.text.isNotBlank() &&
                            (uiState == DynamicIslandState.RESULT || uiState == DynamicIslandState.ERROR)
                        ) {
                            detailText.text = ""
                        }
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        // Any audible energy restarts the "nothing said for 5s" window.
                        if (rmsdB > 1f) scheduleSilenceDot()
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        cancelSilenceDot()
                        if (listenMode == ListenMode.ONE_SHOT) {
                            setUiState(DynamicIslandState.THINKING)
                        }
                    }

                    override fun onError(error: Int) {
                        val wasWake = listenMode == ListenMode.WAKE
                        val wasOneShot = listenMode == ListenMode.ONE_SHOT
                        val onDot = islandMode == IslandMode.DOT
                        stopListeningInternal()
                        cancelSilenceDot()
                        MarcusLogStore.append("Island recognizer error $error (wake=$wasWake, oneShot=$wasOneShot)")
                        if (wasOneShot && !onDot) {
                            // Nothing usable was said → fold back to the dot.
                            goDot()
                        } else if (wasOneShot) {
                            if (wakeSessionActive && !isMuted()) handler.postDelayed(wakeRestartRunnable, 250)
                        }
                        if (wasWake && wakeSessionActive && !isMuted() && islandMode == IslandMode.DOT) {
                            handler.postDelayed(wakeRestartRunnable, 250)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val spoken = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        val mode = listenMode
                        stopListeningInternal()
                        cancelSilenceDot()
                        cancelSilenceFollowUp()
                        if (spoken.isEmpty()) {
                            if (mode == ListenMode.WAKE && wakeSessionActive) {
                                handler.postDelayed(wakeRestartRunnable, 250)
                            } else if (islandMode != IslandMode.DOT) {
                                goDot()
                            }
                            return
                        }
                        if (mode == ListenMode.WAKE) {
                            if (IntentRouter.containsWakePhrase(spoken)) {
                                handleWakeTranscript(spoken)
                            } else if (wakeSessionActive) {
                                handler.postDelayed(wakeRestartRunnable, 250)
                            }
                        } else {
                            submitCommand(spoken, "Voice")
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                            .trim()
                        if (text.isBlank()) return
                        scheduleSilenceDot()
                        lastIslandActivityMs = SystemClock.uptimeMillis()
                        if (listenMode == ListenMode.ONE_SHOT) {
                            // Live transcript in the expanded agent panel.
                            if (islandMode == IslandMode.EXPANDED) {
                                detailText.text = text
                                if (detailScroll.visibility != View.VISIBLE) detailScroll.visibility = View.VISIBLE
                                fitDetailHeight()
                            }
                            return
                        }
                        if (listenMode != ListenMode.WAKE) return
                        if (!IntentRouter.containsWakePhrase(text)) return
                        val after = IntentRouter.afterWakePhrase(text)
                        stopListeningInternal()
                        handleWakeTranscript(after.ifBlank { "Hey Marcus" })
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, OperatorProfileStore(applicationContext).profile.language)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra("android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 1800L)
                }
                startListening(intent)
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Voice recognizer could not start: ${e.message}")
            stopListeningInternal()
            voiceSessionActive = false
            goDot()
        }
    }

    private fun handleWakeTranscript(transcript: String) {
        // The wake recognizer restarts right after a hit; ignore a duplicate
        // detection of the same utterance so the capsule/TTS doesn't double-fire.
        val now = SystemClock.uptimeMillis()
        if (now - lastWakeHandledMs < WAKE_DEBOUNCE_MS) {
            MarcusLogStore.append("Island: duplicate wake ignored")
            return
        }
        lastWakeHandledMs = now
        cancelSilenceDot()
        cancelSilenceFollowUp()
        val after = IntentRouter.afterWakePhrase(transcript)
        if (islandMode == IslandMode.DOT) setCapsule()
        setUiState(DynamicIslandState.WAKE_DETECTED)
        if (after.isBlank()) {
            val line = MarcusPersonaEngine.spokenLine(MarcusPersonaEngine.SpokenLine.HERE)
            if (islandMode == IslandMode.EXPANDED) {
                detailText.text = line
                detailScroll.visibility = View.VISIBLE
                fitDetailHeight()
            }
            voiceSessionActive = true
            sessionUnresolved = true
            // Speak only after the 320ms dot→capsule morph lands, so the
            // acknowledgement never plays before the island has formed.
            wakePromptRunnable?.let { handler.removeCallbacks(it) }
            val prompt = Runnable {
                if (uiState == DynamicIslandState.WAKE_DETECTED) {
                    MarcusVoiceEngine.speak(applicationContext, line, OperatorProfileStore(applicationContext).profile.language)
                }
            }
            wakePromptRunnable = prompt
            handler.postDelayed(prompt, WAKE_PROMPT_DELAY_MS)
        } else {
            voiceSessionActive = true
            followUpSpokenThisSession = false
            sessionUnresolved = true
            submitCommand(after, "Wake")
        }
    }

    private fun stopListeningInternal() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        listenMode = ListenMode.NONE
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    // ----------------------------------------------------- speaking observation

    /**
     * TTS start/stop drives the speaking state: the right control swaps to a stop
     * square, the panel/ capsule stay awake, and when Marcus finishes the session
     * either listens again (capsule) or folds to the dot after 5s of silence.
     */
    private fun onSpeakingChanged(speaking: Boolean) {
        if (!::themeConfig.isInitialized) return
        handler.removeCallbacks(speakingFallbackRunnable)
        if (speaking) {
            cancelSilenceDot()
            cancelSilenceFollowUp()
            setUiState(DynamicIslandState.SPEAKING)
            // Safety net if a TTS engine skips its completion callback.
            handler.postDelayed(speakingFallbackRunnable, 25_000)
            return
        }
        if (uiState == DynamicIslandState.SPEAKING) {
            uiState = when {
                islandMode == IslandMode.EXPANDED -> DynamicIslandState.RESULT
                islandMode == IslandMode.DOT -> DynamicIslandState.IDLE
                else -> DynamicIslandState.WAITING
            }
        }
        if (islandMode == IslandMode.DOT) {
            updateCapsuleChrome()
            if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                handler.postDelayed(wakeRestartRunnable, 250)
            }
            return
        }
        updateCapsuleChrome()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        when (islandMode) {
            IslandMode.CAPSULE -> {
                if (voiceSessionActive && !busy && !isMuted() && hasMicPermission() &&
                    SpeechRecognizer.isRecognitionAvailable(this)
                ) {
                    startOneShotRecognizer()
                } else if (!busy && !isMuted()) {
                    scheduleIdleCheck()
                } else {
                    scheduleIdleCheck()
                }
            }
            IslandMode.EXPANDED -> {
                if (voiceSessionActive && !busy && !isMuted() && hasMicPermission() &&
                    SpeechRecognizer.isRecognitionAvailable(this) &&
                    latestOutcome?.state != CommandState.APPROVAL &&
                    latestOutcome?.state != CommandState.QUEUED
                ) {
                    startOneShotRecognizer()
                } else {
                    scheduleIdleCheck()
                }
            }
            IslandMode.DOT -> {
                if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                    handler.postDelayed(wakeRestartRunnable, 250)
                }
            }
        }
    }

    // ---------------------------------------------------------- proactive voice

    private fun scheduleSilenceFollowUp() {
        cancelSilenceFollowUp()
        if (!themeConfig.proactiveVoice) return
        handler.postDelayed(silenceFollowUpRunnable, ProactiveVoicePolicy.FOLLOW_UP_DELAY_MS)
    }

    private fun cancelSilenceFollowUp() {
        handler.removeCallbacks(silenceFollowUpRunnable)
    }

    private fun fireSilenceFollowUp() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val should = ProactiveVoicePolicy.shouldFollowUp(
            proactiveEnabled = themeConfig.proactiveVoice,
            globalMicMuted = themeConfig.globalMicMuted,
            quietHoursEnabled = themeConfig.proactiveQuietHours,
            hourOfDay = hour,
            sessionActive = voiceSessionActive && islandMode != IslandMode.DOT,
            unresolved = sessionUnresolved,
            alreadySpokenThisSession = followUpSpokenThisSession
        )
        if (!should) return
        cancelSilenceFollowUp()
        followUpSpokenThisSession = true
        val line = MarcusPersonaEngine.stillHereLine()
        if (islandMode == IslandMode.EXPANDED) {
            detailText.text = line
            detailScroll.visibility = View.VISIBLE
            fitDetailHeight()
        }
        MarcusVoiceEngine.speak(
            applicationContext, line,
            OperatorProfileStore(applicationContext).profile.language
        )
    }

    // ------------------------------------------------------------ command flow

    private fun submitCommand(command: String, source: String) {
        if (busy) return
        busy = true
        cancelSilenceDot()
        cancelSilenceFollowUp()
        cancelIdleCheck()
        val id = ExecutionStore.begin(command, AutonomyMode.AUTO, "Island $source")
        latestEntryId = id
        latestOutcome = null
        confirmArmed = false
        setUiState(DynamicIslandState.EXECUTING)
        if (islandMode == IslandMode.EXPANDED) {
            detailText.text = command
            detailScroll.visibility = View.VISIBLE
            fitDetailHeight()
        }
        scope.launch {
            try {
                val outcome = orchestrator.handle(
                    rawInput = command,
                    speakResponse = true,
                    voiceInitiated = true
                )
                ExecutionStore.complete(id, outcome)
                onOutcomeReceived(outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Island command failed: ${e.message}")
                val profile = OperatorProfileStore(applicationContext).profile
                val outcome = CommandOutcome(
                    "I could not confirm that, my lord. Check command history before retrying.",
                    CommandState.ERROR, profile
                )
                ExecutionStore.complete(id, outcome)
                onOutcomeReceived(outcome)
            } finally {
                busy = false
                if (islandMode != IslandMode.DOT) scheduleIdleCheck()
            }
        }
    }

    private fun onOutcomeReceived(outcome: CommandOutcome) {
        latestOutcome = outcome
        val resolved = outcome.state in setOf(
            CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER,
            CommandState.LOCAL_EXECUTED, CommandState.COMPLETED,
            CommandState.SANDBOX_SUCCEEDED
        )
        sessionUnresolved = !resolved
        val failed = outcome.state == CommandState.ERROR || outcome.state == CommandState.FAILED ||
            outcome.state == CommandState.LOCAL_FAILED || outcome.state == CommandState.SANDBOX_FAILED
        val approvedPending = outcome.state == CommandState.APPROVAL || outcome.state == CommandState.QUEUED
        if (MarcusVoiceEngine.isSpeaking()) {
            setUiState(DynamicIslandState.SPEAKING)
        } else {
            setUiState(if (failed) DynamicIslandState.ERROR else DynamicIslandState.RESULT)
        }
        if (approvedPending) {
            if (islandMode != IslandMode.EXPANDED) expandIsland()
        }
        detailText.text = outcome.message
        if (approvedPending) {
            if (detailScroll.visibility != View.VISIBLE) detailScroll.visibility = View.VISIBLE
            fitDetailHeight()
            updateApprovalRow(outcome)
        } else {
            updateApprovalRow(null)
            if (islandMode == IslandMode.EXPANDED) {
                detailScroll.visibility = View.VISIBLE
                fitDetailHeight()
            }
        }
        updateCapsuleChrome()
        if (!approvedPending && !MarcusVoiceEngine.isSpeaking()) {
            if (islandMode == IslandMode.CAPSULE && voiceSessionActive && !isMuted() &&
                hasMicPermission() && SpeechRecognizer.isRecognitionAvailable(this)
            ) {
                startOneShotRecognizer()
            } else {
                scheduleIdleCheck()
            }
        }
    }

    private fun observeExecution() {
        scope.launch {
            ExecutionStore.entries.collect { entries ->
                val latest = entries.firstOrNull()
                latestEntryId = latest?.id
                latestOutcome = latest?.outcome
                if (islandMode == IslandMode.EXPANDED) updateLatestReceipt()
            }
        }
    }

    private fun updateLatestReceipt() {
        if (!::detailText.isInitialized) return
        val outcome = latestOutcome
        if (outcome != null && (uiState == DynamicIslandState.RESULT || uiState == DynamicIslandState.ERROR ||
                uiState == DynamicIslandState.WAITING)
        ) {
            detailText.text = outcome.message
            if (detailText.text.isNotBlank()) detailScroll.visibility = View.VISIBLE
            fitDetailHeight()
            updateApprovalRow(outcome)
        }
    }

    private fun updateApprovalRow(outcome: CommandOutcome?) {
        if (!::approvalRow.isInitialized) return
        if (islandMode != IslandMode.EXPANDED || outcome == null) {
            approvalRow.visibility = View.GONE
            return
        }
        when (outcome.state) {
            CommandState.APPROVAL -> {
                approvalRow.visibility = View.VISIBLE
                if (detailText.text.isNotBlank()) detailScroll.visibility = View.VISIBLE
                approveButton.visibility = View.VISIBLE
                cancelButton.visibility = View.VISIBLE
                approveButton.text = if (confirmArmed && confirmApprove) "Confirm approve" else "Approve"
                approveButton.isEnabled = outcome.approvalReviewReady || confirmArmed
                approveButton.alpha = if (approveButton.isEnabled) 1f else 0.5f
                cancelButton.text = if (confirmArmed && !confirmApprove) "Confirm cancel" else "Cancel"
                refitExpandedWindow()
            }
            CommandState.QUEUED -> {
                approvalRow.visibility = View.VISIBLE
                if (detailText.text.isNotBlank()) detailScroll.visibility = View.VISIBLE
                approveButton.visibility = View.GONE
                cancelButton.visibility = View.VISIBLE
                cancelButton.text = if (confirmArmed && !confirmApprove) "Confirm cancel" else "Cancel queued"
                refitExpandedWindow()
            }
            else -> {
                approvalRow.visibility = View.GONE
                refitExpandedWindow()
            }
        }
    }

    private fun onApproveClicked() {
        val outcome = latestOutcome ?: return
        if (outcome.state != CommandState.APPROVAL || outcome.commandId.isBlank() || busy) return
        if (!confirmArmed) {
            if (!outcome.approvalReviewReady) {
                detailText.text = "Approval is disabled until every reported action includes review details, my lord."
                return
            }
            confirmArmed = true
            confirmApprove = true
            val prompt = ExecutionStore.entries.value.firstOrNull { it.id == latestEntryId }?.prompt.orEmpty()
            detailText.text = buildString {
                append("Review before approving, my lord.\n\nRequest:\n")
                append(prompt)
                append("\n\nReported actions:\n")
                outcome.actionReceipts.forEachIndexed { index, receipt ->
                    if (index > 0) append("\n\n")
                    append(index + 1).append(". ").append(receipt.label).append('\n')
                    append(receipt.reviewDetail.ifBlank { "Review details unavailable." })
                }
                append("\n\nTap Confirm approve to release this command.")
            }
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        resolveLatest(approve = true)
    }

    private fun onCancelClicked() {
        val outcome = latestOutcome ?: return
        if (outcome.commandId.isBlank() || busy) return
        if (!confirmArmed) {
            confirmArmed = true
            confirmApprove = false
            val prompt = ExecutionStore.entries.value.firstOrNull { it.id == latestEntryId }?.prompt.orEmpty()
            detailText.text = "Cancel this ${outcome.state.name.lowercase()} command, my lord?\n\n$prompt"
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        resolveLatest(approve = false)
    }

    private fun resolveLatest(approve: Boolean) {
        val id = latestEntryId ?: return
        val outcome = latestOutcome ?: return
        val commandId = outcome.commandId
        if (commandId.isBlank() || busy) return
        if (!approve && outcome.state != CommandState.APPROVAL && outcome.state != CommandState.QUEUED) return
        if (approve && !outcome.approvalReviewReady) {
            detailText.text = "Approval stays disabled until every reported action includes review details."
            return
        }
        busy = true
        approvalRow.visibility = View.GONE
        setUiState(DynamicIslandState.EXECUTING)
        scope.launch {
            try {
                val client = MarcusApiClient(MarcusConfig(applicationContext))
                val response = if (approve) client.approveCommand(commandId) else client.cancelCommand(commandId)
                val result = commandActionOutcome(
                    response,
                    OperatorProfileStore(applicationContext).profile,
                    approve
                )
                ExecutionStore.replaceOutcome(id, result, if (approve) "Approval result" else "Cancellation result")
                onOutcomeReceived(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Island resolve failed: ${e.message}")
                detailText.text = "That could not be confirmed, my lord. Check command history before retrying."
                setUiState(DynamicIslandState.ERROR)
            } finally {
                busy = false
                if (islandMode != IslandMode.DOT) scheduleIdleCheck()
            }
        }
    }

    // -------------------------------------------------------------- controls

    private fun toggleGlobalMute() {
        val nowMuted = !themeConfig.globalMicMuted
        themeConfig.globalMicMuted = nowMuted
        handler.removeCallbacks(muteHoldRunnable)
        if (nowMuted) {
            // Keep the wake preference as-is: muting pauses listening, it must
            // not silently turn the user's wake setting off.
            emergencyStopVoiceSession(keepWakePreference = true)
            themeConfig.globalMicMuted = true
            if (islandMode == IslandMode.DOT) setCapsule()
            setUiState(DynamicIslandState.WAITING)
            updateCapsuleChrome()
            MarcusLogStore.append("Island: microphone muted")
            // Hold the muted capsule (with its "Muted" label) so the unmute
            // mic stays visible and reachable until the user taps or leaves.
            handler.postDelayed(muteHoldRunnable, MUTED_HOLD_MS)
        } else {
            setUiState(DynamicIslandState.WAITING)
            updateCapsuleChrome()
            MarcusLogStore.append("Island: microphone unmuted")
            if (themeConfig.islandWakeListening && themeConfig.islandEnabled) {
                wakeSessionActive = true
                if (islandMode == IslandMode.DOT) startWakeRecognizer()
            } else if (islandMode == IslandMode.CAPSULE) {
                scheduleIdleCheck()
            }
        }
    }

    /** Muted capsule folds back to the dot after a calm 6s if untouched. */
    private val muteHoldRunnable = Runnable {
        if (islandMode == IslandMode.CAPSULE && isMuted()) goDot()
    }

    /** Emergency stop: recognition, TTS, proactive timer and wake session halt now. */
    private fun emergencyStopVoiceSession(keepWakePreference: Boolean = true) {
        cancelSilenceFollowUp()
        cancelSilenceDot()
        cancelIdleCheck()
        handler.removeCallbacks(wakeRestartRunnable)
        stopListeningInternal()
        handler.removeCallbacks(speakingFallbackRunnable)
        MarcusVoiceEngine.stop(applicationContext)
        voiceSessionActive = false
        sessionUnresolved = false
        followUpSpokenThisSession = false
        if (uiState == DynamicIslandState.SPEAKING || uiState == DynamicIslandState.LISTENING) {
            uiState = DynamicIslandState.WAITING
        }
        if (!keepWakePreference) {
            wakeSessionActive = false
            themeConfig.islandWakeListening = false
        }
        updateCapsuleChrome()
        val approvalVisible = ::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE
        if (!approvalVisible) {
            goDot()
        } else {
            setUiState(DynamicIslandState.WAITING)
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun font(resource: Int): Typeface =
        ResourcesCompat.getFont(this, resource) ?: Typeface.DEFAULT

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Marcus Dynamic Island", NotificationManager.IMPORTANCE_LOW).apply {
                description = "User-initiated floating Marcus controls"
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val consoleIntent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val console = PendingIntent.getActivity(
            this, 42, consoleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 43,
            Intent(this, FloatingChatHeadService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask_marcus)
            .setLargeIcon(com.jarvis.agent.notification.MarcusNotifications.appIconBitmap(this))
            .setColor(com.jarvis.agent.notification.MarcusNotifications.ACCENT)
            .setContentTitle("Marcus Dynamic Island")
            .setContentText("Tap the dot to talk · swipe down to expand.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "User-initiated top dot/capsule. Android may restrict or stop background work; " +
                        "voice and actions still require their normal permissions and approvals."
                )
            )
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(console)
            .addAction(0, "Open Marcus", console)
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onDestroy() {
        _running.value = false
        morphAnimator?.cancel()
        MarcusVoiceEngine.setSpeakingListener(null)
        if (::auraOrb.isInitialized) auraOrb.stopAura()
        if (::dotView.isInitialized) dotView.stopPulse()
        handler.removeCallbacksAndMessages(null)
        stopListeningInternal()
        MarcusVoiceEngine.stop(applicationContext)
        scope.cancel()
        if (::windowManager.isInitialized && ::rootView.isInitialized) {
            runCatching { windowManager.removeView(rootView) }
        }
        super.onDestroy()
    }

    /**
     * Resting state — one small glowing point with a soft breathing aura.
     * Green while idle, red when the last command could not be confirmed.
     */
    private class DotView(context: Context) : View(context) {

        private var alert = false
        private var phase = 0f
        private val density = resources.displayMetrics.density
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private var glow: RadialGradient? = null
        private var glowSize = 0
        private var glowColor = 0

        private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { animation ->
                phase = animation.animatedValue as Float
                invalidate()
            }
        }

        fun setAlert(value: Boolean) {
            if (alert == value) return
            alert = value
            invalidate()
        }

        fun startPulse() {
            if (!pulse.isStarted) pulse.start()
        }

        fun stopPulse() {
            if (pulse.isStarted) pulse.cancel()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            startPulse()
        }

        override fun onDetachedFromWindow() {
            stopPulse()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val base = if (alert) Color.rgb(248, 113, 113) else Color.rgb(3, 236, 93)
            val maxR = (minOf(w, h) / 2f).coerceAtLeast(1f)
            if (glow == null || glowSize != w || glowColor != base) {
                glowSize = w
                glowColor = base
                glow = RadialGradient(
                    w / 2f, h / 2f, maxR,
                    intArrayOf(
                        Color.argb(150, Color.red(base), Color.green(base), Color.blue(base)),
                        Color.argb(46, Color.red(base), Color.green(base), Color.blue(base)),
                        Color.argb(0, Color.red(base), Color.green(base), Color.blue(base))
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            // Breathing glow halo.
            fillPaint.shader = glow
            fillPaint.alpha = (150 + 90 * phase).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(w / 2f, h / 2f, maxR, fillPaint)
            fillPaint.shader = null
            // Crisp core point.
            val core = (3.4f + 0.5f * phase) * density
            fillPaint.color = base
            fillPaint.alpha = 255
            canvas.drawCircle(w / 2f, h / 2f, core, fillPaint)
            fillPaint.color = Color.argb(210, 255, 255, 255)
            canvas.drawCircle(w / 2f - core * 0.28f, h / 2f - core * 0.28f, core * 0.34f, fillPaint)
        }
    }

    /**
     * Compact control on the right edge of the capsule: a mic that toggles the
     * global microphone mute, which swaps to a rounded stop square while Marcus
     * is speaking (tap = silence). Canvas-drawn so it matches the island glass.
     */
    private class ControlIconView(context: Context) : View(context) {

        enum class Icon { MIC, MIC_MUTED, STOP }

        var icon = Icon.MIC
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        /** True while actively listening/speaking → accent colour. */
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
        private val green = Color.rgb(3, 236, 93)
        private val red = Color.rgb(248, 113, 113)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) / 2f

            // Subtle circular chip behind the glyph.
            fill.color = when {
                icon == Icon.STOP -> Color.argb(38, 255, 255, 255)
                icon == Icon.MIC_MUTED -> Color.argb(38, 248, 113, 113)
                active -> Color.argb(42, 3, 236, 93)
                else -> Color.argb(22, 255, 255, 255)
            }
            canvas.drawCircle(cx, cy, r, fill)

            when (icon) {
                Icon.STOP -> {
                    val side = r * 0.78f
                    fill.color = Color.rgb(245, 245, 247)
                    canvas.drawRoundRect(
                        cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f,
                        side * 0.26f, side * 0.26f, fill
                    )
                }
                Icon.MIC, Icon.MIC_MUTED -> {
                    val color = when (icon) {
                        Icon.MIC_MUTED -> Color.rgb(160, 160, 170)
                        else -> if (active) green else Color.rgb(238, 238, 242)
                    }
                    // Mic body (rounded capsule).
                    val bodyW = r * 0.42f
                    val bodyTop = cy - r * 0.56f
                    val bodyBottom = cy + r * 0.02f
                    fill.color = color
                    canvas.drawRoundRect(
                        cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyBottom,
                        bodyW / 2f, bodyW / 2f, fill
                    )
                    // Stand arc + stem.
                    stroke.color = color
                    stroke.strokeWidth = 1.6f * density
                    canvas.drawArc(
                        cx - r * 0.42f, cy - r * 0.22f, cx + r * 0.42f, cy + r * 0.42f,
                        0f, 180f, false, stroke
                    )
                    canvas.drawLine(cx, cy + r * 0.42f, cx, cy + r * 0.62f, stroke)
                    if (icon == Icon.MIC_MUTED) {
                        stroke.color = red
                        stroke.strokeWidth = 1.9f * density
                        canvas.drawLine(cx - r * 0.52f, cy - r * 0.52f, cx + r * 0.52f, cy + r * 0.52f, stroke)
                    }
                }
            }
        }
    }

    /**
     * Aura Orb — the "wow" layer behind the expanded capsule.
     *
     * Draws (inside the capsule's rounded-rect window, behind its translucent
     * fill):
     *   • a slow rotating green→teal sweep "aurora" hugging the capsule border,
     *   • a breathing radial glow whose intensity follows the island state,
     *   • a bright scanner dot + slim specular arc on the top edge,
     *   • a one-shot expanding pulse ring when the capsule bursts open.
     * Everything is Canvas-drawn (no bitmaps, no shaders per frame) and pauses
     * itself when detached or collapsed — it never runs in the background.
     */
    private class AuraOrbView(context: Context) : View(context) {

        enum class AuraMode { IDLE, LISTENING, THINKING, SPEAKING, ERROR }

        /** Extra inset (dp) so the orb follows the corner-radius spring during morphs. */
        var insetDp: Float = 0f

        /** 1f right after expanding; decays to 0 and drives the burst ring. */
        var burst: Float = 0f

        private var auraMode = AuraMode.IDLE
        private var phase = 0f
        private var running = false

        private val density = resources.displayMetrics.density
        private val green = Color.rgb(3, 236, 93)
        private val teal = Color.rgb(103, 232, 249)
        private val red = Color.rgb(248, 113, 113)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()
        private var glowShader: RadialGradient? = null
        private var shaderW = 0
        private var shaderH = 0
        private var shaderAccent = 0

        private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 5200
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animation ->
                phase = animation.animatedValue as Float
                if (burst > 0f) burst = (burst - 0.012f).coerceAtLeast(0f)
                invalidate()
            }
        }

        fun setAuraMode(mode: AuraMode) {
            if (auraMode == mode) return
            auraMode = mode
            invalidate()
        }

        fun startAura() {
            if (running) return
            running = true
            ticker.start()
        }

        fun stopAura() {
            running = false
            if (ticker.isStarted) ticker.cancel()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (visibility == View.VISIBLE) startAura()
        }

        override fun onDetachedFromWindow() {
            stopAura()
            super.onDetachedFromWindow()
        }

        private fun accentColor(): Int = if (auraMode == AuraMode.ERROR) red else green

        private fun buildShaders(w: Int, h: Int) {
            val base = accentColor()
            if (w == shaderW && h == shaderH && shaderAccent == base) return
            shaderW = w
            shaderH = h
            shaderAccent = base
            glowShader = RadialGradient(
                w / 2f, h * 0.42f,
                (w * 0.72f).coerceAtLeast(1f),
                intArrayOf(
                    Color.argb(64, Color.red(base), Color.green(base), Color.blue(base)),
                    Color.argb(20, Color.red(base), Color.green(base), Color.blue(base)),
                    Color.argb(0, Color.red(base), Color.green(base), Color.blue(base))
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            buildShaders(w, h)

            val pulse = 0.5f + 0.5f * sin(phase * 2f * 6.2831855f)
            val speed = when (auraMode) {
                AuraMode.LISTENING -> 2.2f
                AuraMode.THINKING -> 1.8f
                AuraMode.SPEAKING -> 2.6f
                AuraMode.ERROR -> 0.6f
                AuraMode.IDLE -> 1f
            }
            // Seam-free rotation: derived from the clock, not the looping phase.
            val seconds = SystemClock.uptimeMillis() / 1000f
            val rotationDeg = ((seconds * speed * 80f) % 360f)
            val energy = when (auraMode) {
                AuraMode.LISTENING -> 0.75f + 0.25f * pulse
                AuraMode.THINKING -> 0.65f + 0.2f * pulse
                AuraMode.SPEAKING -> 0.8f + 0.2f * pulse
                AuraMode.ERROR -> 0.7f
                AuraMode.IDLE -> 0.45f + 0.15f * pulse
            }

            val inset = ((4f + insetDp) * density).coerceAtLeast(0f)
            val radius = ((26f - insetDp) * density).coerceAtLeast(density)
            rect.set(inset, inset, w - inset, h - inset)

            // 1) Breathing radial glow filling the capsule.
            glowShader?.let { shader ->
                fillPaint.shader = shader
                fillPaint.alpha = (255 * energy * 0.55f).roundToInt().coerceIn(0, 255)
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
                fillPaint.shader = null
            }

            // 2) Rotating aurora comet hugging the border, drawn as short arc
            //    segments whose alpha follows the distance from the sweep head.
            strokePaint.shader = null
            val strokeInset = 3f * density
            rect.set(strokeInset, strokeInset, w - strokeInset, h - strokeInset)
            val outerRadius = radius.coerceAtMost((h - strokeInset * 2) / 2f)
            val segmentCount = 30
            val sweepStep = 360f / segmentCount
            for (segment in 0 until segmentCount) {
                val angle = segment * sweepStep
                val delta = ((angle - rotationDeg) % 360f + 360f) % 360f
                val distance = if (delta <= 180f) delta else 360f - delta
                val closeness = 1f - (distance / 180f)
                val comet = closeness * closeness * closeness
                if (comet < 0.02f) continue
                val mix = comet.coerceIn(0f, 1f)
                val r = (Color.red(green) + (Color.red(teal) - Color.red(green)) * (1f - mix) * 0.6f).roundToInt()
                val g = (Color.green(green) + (Color.green(teal) - Color.green(green)) * (1f - mix) * 0.6f).roundToInt()
                val b = (Color.blue(green) + (Color.blue(teal) - Color.blue(green)) * (1f - mix) * 0.6f).roundToInt()
                val accent = if (auraMode == AuraMode.ERROR) red else Color.rgb(r, g, b)
                for (layer in 0 until 2) {
                    strokePaint.strokeWidth = (1.6f + layer * 1.8f) * density
                    strokePaint.alpha = (235f * comet * energy * (if (layer == 0) 1f else 0.45f))
                        .roundToInt().coerceIn(0, 255)
                    strokePaint.color = accent
                    canvas.drawArc(rect, angle - sweepStep * 0.5f, sweepStep * 1.9f, false, strokePaint)
                }
            }
            strokePaint.alpha = 255

            // 3) Slim specular arc on the top edge (glass highlight) + scanner dot.
            strokePaint.shader = null
            strokePaint.strokeWidth = 1.6f * density
            strokePaint.color = Color.argb((70 * energy).roundToInt().coerceIn(0, 255), 255, 255, 255)
            canvas.drawArc(rect, 200f, 140f, false, strokePaint)

            val angleRad = Math.toRadians((rotationDeg * 1.0) % 360.0 - 90.0)
            val cx = rect.centerX() + (rect.width() / 2f) * kotlin.math.cos(angleRad).toFloat()
            val cy = rect.centerY() + (rect.height() / 2f) * kotlin.math.sin(angleRad).toFloat()
            fillPaint.color = accentColor()
            fillPaint.alpha = (255 * energy).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, 2.2f * density, fillPaint)
            fillPaint.alpha = 255

            // 4) Burst ring right after open (one-shot).
            if (burst > 0.01f) {
                val grow = (1f - burst) * 9f * density
                val burstInset = (2f * density) - grow
                rect.set(burstInset, burstInset, w - burstInset, h - burstInset)
                strokePaint.strokeWidth = (2.4f * burst + 0.6f) * density
                strokePaint.color = Color.argb((150 * burst).roundToInt().coerceIn(0, 255), 3, 236, 93)
                canvas.drawRoundRect(rect, radius + grow, radius + grow, strokePaint)
                strokePaint.color = Color.argb(255, 255, 255, 255)
            }
        }
    }
}
