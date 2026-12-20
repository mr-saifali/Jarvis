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
import android.graphics.PixelFormat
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
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import com.jarvis.agent.commandActionOutcome
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.friendlyStatusLabel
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

/** Unified Dynamic Island presentation/session states (spec Part 3). */
enum class DynamicIslandState {
    IDLE, WAKE_DETECTED, EXPANDING, LISTENING, THINKING, SPEAKING,
    EXECUTING, WAITING, RESULT, ERROR, COLLAPSING
}

/**
 * Project Marcus 2.0 — true top-anchored Dynamic Island overlay.
 *
 * One morphing capsule window, positioned by [DynamicIslandPositionManager]
 * (see docs/DYNAMIC_ISLAND_DIAGNOSTIC.md for why the old pill sat too low and
 * for the honest platform limits). The capsule is always deep black glass —
 * like the system island it imitates — regardless of the app theme.
 *
 * Voice honesty: wake listening uses `SpeechRecognizer` partial results in a
 * user-started foreground-service session. SpeechRecognizer offers **no**
 * guaranteed always-on background hotword detection; it requires the island
 * session the user started (visible pill + system mic indicator), and every
 * restart is visible in the pill state. There is no hidden recording.
 */
class FloatingChatHeadService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var rootView: FrameLayout
    private lateinit var capsule: LinearLayout
    private lateinit var waveform: WaveformView
    private lateinit var auraOrb: AuraOrbView
    private lateinit var compactRowView: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var auraDivider: View
    private lateinit var secondaryStrip: HorizontalScrollView
    private lateinit var pillArt: ImageView
    private lateinit var pillTitle: TextView
    private lateinit var statusText: TextView
    private lateinit var detailText: TextView
    private lateinit var controlsRow: LinearLayout
    private lateinit var secondaryRow: LinearLayout
    private lateinit var approvalRow: LinearLayout
    private lateinit var talkButton: TextView
    private lateinit var wakeButton: TextView
    private lateinit var muteButton: TextView
    private lateinit var approveButton: TextView
    private lateinit var cancelButton: TextView
    private lateinit var windowParams: WindowManager.LayoutParams
    private lateinit var themeConfig: MarcusConfig
    private val orchestrator by lazy { JarvisOrchestrator(applicationContext) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private var speechRecognizer: SpeechRecognizer? = null
    private var morphAnimator: ValueAnimator? = null
    private var chromeExpanded = false
    private var liveRadiusDp = 20f
    private var expandStartedMs = 0L

    private var geometry: DynamicIslandPositionManager.CollectedGeometry? = null
    private var uiState = DynamicIslandState.IDLE
    private var expanded = false
    private var busy = false

    private enum class ListenMode { NONE, ONE_SHOT, WAKE }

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

    private val autoCollapseRunnable = Runnable {
        if (uiState == DynamicIslandState.RESULT || uiState == DynamicIslandState.ERROR) {
            collapseIsland()
        }
    }

    /** Expanded island with no activity for 5s folds back to the dot (session ends). */
    private val idleCollapseRunnable = object : Runnable {
        override fun run() {
            if (!expanded) return
            val approvalVisible = ::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE
            val busyState = uiState == DynamicIslandState.SPEAKING ||
                uiState == DynamicIslandState.THINKING ||
                uiState == DynamicIslandState.EXECUTING ||
                uiState == DynamicIslandState.EXPANDING ||
                uiState == DynamicIslandState.COLLAPSING
            if (!approvalVisible && !busyState &&
                SystemClock.uptimeMillis() - lastIslandActivityMs > 5_000L
            ) {
                collapseIsland()
                return
            }
            handler.postDelayed(this, 700)
        }
    }
    private val silenceFollowUpRunnable = Runnable { fireSilenceFollowUp() }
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
        const val EXTRA_WAKE_ENABLED = "wake_enabled"

        private val IVORY = Color.rgb(236, 236, 236)
        private val ASH = Color.rgb(180, 180, 180)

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
        themeConfig = MarcusConfig(applicationContext)
        try {
            geometry = DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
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
                    refreshCompactStatus()
                }
            }
            ACTION_EMERGENCY_STOP -> emergencyStopVoiceSession()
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
            // Rotation / fold / resize: geometry must never go stale (TEST C).
            refreshGeometry()
            applyPosition(animated = false)
        }
    }

    // ------------------------------------------------------------------ views

    private fun buildIslandWindow() {
        val geo = geometry ?: DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
        geometry = geo

        rootView = FrameLayout(this).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            contentDescription = "Marcus Dynamic Island. Tap to talk."
        }

        capsule = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = capsuleBackground()
            elevation = dp(6).toFloat()
            setPadding(dp(8), dp(5), dp(8), dp(5))
        }

        auraOrb = AuraOrbView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        rootView.addView(auraOrb)

        val compactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(2))
        }
        compactRowView = compactRow
        waveform = WaveformView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(18))
        }
        // Rounded-square artwork thumbnail (Spotify-style album art slot).
        pillArt = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(8) }
            setImageResource(R.drawable.marcus_logo)
            contentDescription = "Marcus"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.rgb(9, 9, 11))
            }
            clipToOutline = true
        }
        pillTitle = TextView(this).apply {
            text = "Marcus"
            textSize = 12.5f
            typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        statusText = TextView(this).apply {
            text = "Ready"
            textSize = 10f
            typeface = font(R.font.geist)
            setTextColor(ASH)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.VISIBLE
        }
        val textColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textColumn.addView(pillTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        textColumn.addView(statusText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        compactRow.addView(pillArt)
        compactRow.addView(
            textColumn,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) }
        )
        compactRow.addView(waveform)
        capsule.addView(compactRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Thin aurora divider (fades in when the capsule expands).
        auraDivider = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.argb(0, 3, 236, 93),
                    Color.argb(150, 3, 236, 93),
                    Color.argb(0, 3, 236, 93)
                )
            ).apply { setSize(1, dp(1)) }
            visibility = View.INVISIBLE
        }
        capsule.addView(auraDivider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(8)
        })

        // Detail lives in a scroll view capped to ~124dp so long receipts can
        // never push the Talk/controls row off the screen.
        detailScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            visibility = View.GONE
        }
        detailText = TextView(this).apply {
            textSize = 12.5f
            typeface = font(R.font.geist)
            setTextColor(Color.rgb(212, 212, 220))
            setLineSpacing(0f, 1.22f)
            setPadding(0, dp(10), 0, 0)
        }
        detailText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (expanded) fitDetailHeight()
            }
        })
        detailScroll.addView(detailText, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        capsule.addView(detailScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Primary action row: one glowing green Talk capsule.
        controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
            visibility = View.GONE
        }
        talkButton = pillButton("Talk to Marcus", primary = true).apply {
            setOnClickListener { beginVoiceSession() }
            setOnTouchListener(buttonPressFeedback())
        }
        controlsRow.addView(talkButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        capsule.addView(controlsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Secondary controls: one horizontally scrollable strip (wake, mute,
        // open, stop) so they fit every compact pill width without truncation.
        secondaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        wakeButton = pillButton("Wake off").apply {
            setOnClickListener { toggleWakeSession() }
        }
        val muteBtn = pillButton("Mute").also { muteButton = it }
        muteBtn.setOnClickListener { toggleGlobalMute() }
        val openBtn = pillButton("Open").apply {
            setOnClickListener { openConsole() }
        }
        val stopBtn = pillButton("Stop").apply {
            setOnClickListener { emergencyStopVoiceSession() }
        }
        listOf(wakeButton, muteBtn, openBtn, stopBtn).forEach { button ->
            button.background = secondaryChipBackground()
            button.minHeight = dp(34)
            button.setPadding(dp(14), dp(7), dp(14), dp(7))
            button.textSize = 10.5f
            button.setTextColor(IVORY)
            button.setOnTouchListener(buttonPressFeedback())
        }
        val strip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            visibility = View.GONE
        }
        listOf(wakeButton, muteBtn, openBtn, stopBtn).forEach { button ->
            secondaryRow.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(6) })
        }
        strip.addView(secondaryRow)
        capsule.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        secondaryStrip = strip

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
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        rootView.setOnClickListener {
            if (!expanded) {
                expandIsland()
                if (!voiceSessionActive && listenMode == ListenMode.NONE) beginVoiceSession()
            } else if (!(::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE)) {
                collapseIsland()
            }
        }

        windowParams = windowParamsFor(geo.geometry.compactWidthPx, geo.geometry.windowHeightPx, geo.geometry.windowYPx)
        windowManager.addView(rootView, windowParams)
        observeInsets()
        refreshCompactStatus()
        waveform.setMode(WaveformView.Mode.IDLE)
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
     * A top gloss layer (clipped to the same radius) adds the "glass" sheen.
     */
    private fun capsuleBackground(radiusDp: Float = liveRadiusDp): android.graphics.drawable.Drawable {
        val black = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (chromeExpanded) {
                intArrayOf(Color.argb(224, 17, 17, 21), Color.argb(230, 7, 7, 10))
            } else {
                intArrayOf(Color.argb(252, 20, 20, 24), Color.argb(252, 9, 9, 11))
            }
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp.toInt()).toFloat() + (radiusDp % 1f) * resources.displayMetrics.density
            setStroke(
                dp(1),
                if (chromeExpanded) Color.argb(96, 3, 236, 93) else Color.argb(38, 255, 255, 255)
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
            android.view.MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).alpha(0.82f).setDuration(70).start()
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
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
                // Soft outer glow for the one primary action.
                setStroke(dp(1), Color.argb(120, 210, 255, 228))
            }
        } else {
            secondaryChipBackground()
        }
        setPadding(dp(14), dp(11), dp(14), dp(11))
        minHeight = dp(42)
        isClickable = true
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    // ------------------------------------------------------------- expanded refit

    /** Caps the detail area so long receipts scroll instead of stretching the pill. */
    private fun fitDetailHeight() {
        if (!::detailScroll.isInitialized || !::detailText.isInitialized) return
        val geo = geometry
        val expandedWidthPx = geo?.geometry?.expandedWidthPx ?: dp(320)
        val textWidthPx = (expandedWidthPx - dp(14) * 2 - dp(8)).coerceAtLeast(dp(120))
        detailText.measure(
            View.MeasureSpec.makeMeasureSpec(textWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentPx = detailText.measuredHeight + detailText.paddingTop + detailText.paddingBottom
        val maxPx = dp(126)
        val capped = contentPx.coerceIn(dp(1), maxPx)
        val lp = detailScroll.layoutParams
        val changed = lp.height != capped
        if (changed) {
            lp.height = capped
            detailScroll.layoutParams = lp
        }
        if (expanded) {
            detailScroll.scrollTo(0, 0)
            if (changed) refitExpandedWindow()
        }
    }

    /** Re-measures and softly morphs the expanded window after content changes. */
    private fun refitExpandedWindow() {
        if (!expanded || busy || !::rootView.isInitialized || !::windowParams.isInitialized) return
        // Let the open-morph settle first; content-driven refits wait their turn.
        if (SystemClock.uptimeMillis() - expandStartedMs < 400L) return
        val geo = geometry ?: return
        handler.post {
            if (!expanded || !::rootView.isInitialized) return@post
            val targetHeight = measureExpandedHeight()
            if (kotlin.math.abs(targetHeight - windowParams.height) > dp(4)) {
                val targetY = DynamicIslandPositionManager.windowYForHeight(geo.geometry.anchorCenterYPx, targetHeight)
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
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = yPx
            // Draw into the camera/status-bar region where the OEM honours it.
            // This never promotes the overlay above system windows (see report).
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

    // ------------------------------------------------------------- positioning

    private fun refreshGeometry() {
        geometry = DynamicIslandPositionManager.collectGeometry(applicationContext, themeConfig)
    }

    /** Apply current geometry (and any insets refinement) without animation jumps. */
    private fun applyPosition(animated: Boolean) {
        if (!::windowParams.isInitialized || !::rootView.isInitialized) return
        val geo = geometry ?: return
        val targetWidth = if (expanded) geo.geometry.expandedWidthPx else geo.geometry.compactWidthPx
        val targetHeight = if (expanded) {
            rootView.measuredHeight.takeIf { it > 0 } ?: geo.geometry.windowHeightPx
        } else {
            geo.geometry.windowHeightPx
        }
        val targetY = DynamicIslandPositionManager.windowYForHeight(geo.geometry.anchorCenterYPx, targetHeight)
        if (!animated) {
            windowParams.width = targetWidth
            windowParams.height = targetHeight
            windowParams.y = targetY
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
                    // OEM refinement: prefer the window-reported cutout when it appears.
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

    private fun morphTo(
        targetWidthPx: Int,
        targetHeightPx: Int,
        targetYPx: Int,
        interpolator: Interpolator = OvershootInterpolator(0.72f),
        durationMs: Long = 320
    ) {
        val startWidth = windowParams.width.coerceAtLeast(dp(44))
        val startHeight = if (windowParams.height > 0) windowParams.height else rootView.measuredHeight.coerceAtLeast(dp(44))
        val startY = windowParams.y
        val compactRadius = 20f
        val expandedRadius = 26f
        val fromRadius = liveRadiusDp
        val toRadius = if (expanded) expandedRadius else compactRadius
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
                // Corner radius springs with the window: 20dp compact → 26dp expanded.
                liveRadiusDp = (fromRadius + (toRadius - fromRadius) * rawProgress)
                    .coerceIn(compactRadius, expandedRadius)
                if (::capsule.isInitialized) {
                    capsule.background = capsuleBackground(liveRadiusDp)
                }
                if (::auraOrb.isInitialized) {
                    // The orb follows the spring: its corner radius tracks the
                    // capsule's live radius, and it never jumps on refit morphs.
                    auraOrb.insetDp = if (expanded) {
                        (expandedRadius - liveRadiusDp).coerceIn(0f, 6f)
                    } else {
                        (liveRadiusDp - compactRadius).coerceIn(0f, 6f)
                    }
                    auraOrb.invalidate()
                }
            }
            start()
        }
    }

    private fun measureExpandedHeight(): Int {
        // Measure at the expanded width WITHOUT committing window params first,
        // so the morph animator starts from the real current size.
        val widthPx = geometry?.geometry?.expandedWidthPx ?: windowParams.width
        rootView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return rootView.measuredHeight.coerceAtLeast(geometry?.geometry?.windowHeightPx ?: dp(44))
    }

    private fun expandIsland() {
        if (expanded) return
        expanded = true
        chromeExpanded = true
        expandStartedMs = SystemClock.uptimeMillis()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        if (::capsule.isInitialized) {
            // Soft spring overshoot → settles into the final padding.
            capsule.animate()
                .alpha(0.86f).scaleX(0.965f).scaleY(0.94f).setDuration(90)
                .withEndAction {
                    capsule.animate()
                        .alpha(1f).scaleX(1f).scaleY(1f)
                        .setDuration(300)
                        .setInterpolator(OvershootInterpolator(1.1f))
                        .start()
                }
                .start()
            capsule.setPadding(dp(14), dp(11), dp(14), dp(12))
            capsule.background = capsuleBackground()
        }
        if (::auraDivider.isInitialized) {
            auraDivider.visibility = View.VISIBLE
            auraDivider.alpha = 0f
            auraDivider.animate().alpha(1f).setDuration(360).start()
        }
        if (::statusText.isInitialized) statusText.visibility = View.VISIBLE
        if (::pillArt.isInitialized) pillArt.animate().scaleX(1.12f).scaleY(1.12f).setDuration(320)
            .setInterpolator(OvershootInterpolator(1.4f)).start()
        if (::auraOrb.isInitialized) {
            auraOrb.visibility = View.VISIBLE
            auraOrb.alpha = 0f
            auraOrb.burst = 1f
            auraOrb.animate().alpha(1f).setDuration(420).start()
        }
        if (::waveform.isInitialized) waveform.layoutParams.width = dp(24)
        // Reveal the expanded chrome only after the capsule has opened.
        handler.removeCallbacks(idleCollapseRunnable)
        handler.postDelayed(idleCollapseRunnable, 700)
        setUiState(DynamicIslandState.EXPANDING)
        detailText.visibility = View.VISIBLE
        detailScroll.visibility = View.VISIBLE
        controlsRow.visibility = View.VISIBLE
        if (::secondaryStrip.isInitialized) secondaryStrip.visibility = View.VISIBLE
        updateWakeButton()
        updateMuteButton()
        updateLatestReceipt()
        fitDetailHeight()
        revealExpandedChrome()
        val targetHeight = measureExpandedHeight()
        val geo = geometry ?: return
        val targetY = DynamicIslandPositionManager.windowYForHeight(geo.geometry.anchorCenterYPx, targetHeight)
        morphTo(geo.geometry.expandedWidthPx, targetHeight, targetY)
        if (uiState != DynamicIslandState.LISTENING && uiState != DynamicIslandState.THINKING &&
            uiState != DynamicIslandState.EXECUTING && uiState != DynamicIslandState.SPEAKING
        ) {
            setUiState(DynamicIslandState.WAITING)
            if (detailText.text.isNullOrBlank()) {
                detailText.text = "Tap Talk to speak — or say Hey Marcus when wake listening is on."
            }
        }
    }

    /** Staggered fade + rise for detail, Talk, secondary strip and approval rows. */
    private fun revealExpandedChrome() {
        val targets = ArrayList<View>(4)
        if (::detailScroll.isInitialized) targets.add(detailScroll)
        if (::controlsRow.isInitialized) targets.add(controlsRow)
        if (::secondaryStrip.isInitialized) targets.add(secondaryStrip)
        if (::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE) targets.add(approvalRow)
        targets.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = dp(10).toFloat()
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(140L + index * 70L)
                .setDuration(300)
                .setInterpolator(DecelerateInterpolator(1.8f))
                .start()
        }
    }

    private fun collapseIsland() {
        if (!expanded && uiState == DynamicIslandState.IDLE) return
        setUiState(DynamicIslandState.COLLAPSING)
        handler.removeCallbacks(idleCollapseRunnable)
        chromeExpanded = false
        if (::capsule.isInitialized) {
            capsule.setPadding(dp(8), dp(5), dp(8), dp(5))
            capsule.background = capsuleBackground()
            capsule.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        if (::auraDivider.isInitialized) auraDivider.visibility = View.INVISIBLE
        if (::pillArt.isInitialized) pillArt.animate().scaleX(1f).scaleY(1f).setDuration(180).start()
        if (::auraOrb.isInitialized) {
            auraOrb.animate().alpha(0f).setDuration(220).withEndAction {
                if (!expanded && ::auraOrb.isInitialized) auraOrb.visibility = View.GONE
            }.start()
        }
        if (::statusText.isInitialized) statusText.visibility = View.VISIBLE
        if (::waveform.isInitialized) waveform.layoutParams.width = dp(20)
        cancelAutoCollapse()
        cancelSilenceFollowUp()
        if (listenMode == ListenMode.ONE_SHOT) stopListeningInternal()
        voiceSessionActive = false
        expanded = false
        detailText.visibility = View.GONE
        if (::detailScroll.isInitialized) detailScroll.visibility = View.GONE
        controlsRow.visibility = View.GONE
        if (::secondaryStrip.isInitialized) secondaryStrip.visibility = View.GONE
        approvalRow.visibility = View.GONE
        confirmArmed = false
        val geo = geometry ?: return
        // Measure compact height with sections hidden (no window commit yet).
        rootView.measure(
            View.MeasureSpec.makeMeasureSpec(geo.geometry.compactWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val compactHeight = maxOf(rootView.measuredHeight, geo.geometry.windowHeightPx)
        val targetY = DynamicIslandPositionManager.windowYForHeight(geo.geometry.anchorCenterYPx, compactHeight)
        morphTo(geo.geometry.compactWidthPx, compactHeight, targetY)
        handler.postDelayed({ setUiState(DynamicIslandState.IDLE); refreshCompactStatus() }, 280)
    }

    // -------------------------------------------------------------------- state

    private fun setUiState(state: DynamicIslandState) {
        lastIslandActivityMs = SystemClock.uptimeMillis()
        uiState = state
        if (!::waveform.isInitialized) return
        val mode = when (state) {
            DynamicIslandState.LISTENING, DynamicIslandState.WAKE_DETECTED -> WaveformView.Mode.LISTENING
            DynamicIslandState.SPEAKING -> WaveformView.Mode.SPEAKING
            DynamicIslandState.THINKING, DynamicIslandState.EXECUTING -> WaveformView.Mode.THINKING
            DynamicIslandState.ERROR -> WaveformView.Mode.ERROR
            else -> WaveformView.Mode.IDLE
        }
        waveform.setMode(mode)
        if (::auraOrb.isInitialized) {
            auraOrb.setAuraMode(
                when (mode) {
                    WaveformView.Mode.LISTENING -> AuraOrbView.AuraMode.LISTENING
                    WaveformView.Mode.SPEAKING -> AuraOrbView.AuraMode.SPEAKING
                    WaveformView.Mode.THINKING -> AuraOrbView.AuraMode.THINKING
                    WaveformView.Mode.ERROR -> AuraOrbView.AuraMode.ERROR
                    else -> AuraOrbView.AuraMode.IDLE
                }
            )
        }
        if (!expanded) refreshCompactStatus()
    }

    private fun refreshCompactStatus() {
        if (!::statusText.isInitialized) return
        statusText.text = when {
            isMuted() -> "Muted"
            uiState == DynamicIslandState.LISTENING -> "Listening"
            uiState == DynamicIslandState.THINKING -> "Thinking"
            uiState == DynamicIslandState.EXECUTING -> "Working"
            uiState == DynamicIslandState.SPEAKING -> "Speaking"
            wakeSessionActive -> "Hey Marcus"
            else -> "Ready"
        }
        if (expanded && statusText.text.isNullOrBlank()) statusText.text = "Ready"
    }

    private fun isMuted(): Boolean = themeConfig.globalMicMuted

    private fun cancelAutoCollapse() {
        handler.removeCallbacks(autoCollapseRunnable)
    }

    private fun scheduleAutoCollapse(delayMs: Long = 4_500) {
        cancelAutoCollapse()
        handler.postDelayed(autoCollapseRunnable, delayMs)
    }

    // --------------------------------------------------------------- voice core

    private fun beginVoiceSession() {
        if (busy) return
        if (isMuted()) {
            showExpandedMessage("Voice is muted, my lord. Turn off Mute to speak.", DynamicIslandState.ERROR)
            return
        }
        if (!expanded) expandIsland()
        cancelAutoCollapse()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        voiceSessionActive = true
        followUpSpokenThisSession = false
        sessionUnresolved = true
        startOneShotRecognizer()
    }

    private fun startOneShotRecognizer() {
        if (!hasMicPermission()) {
            showExpandedMessage(
                "Microphone permission is needed, my lord. Grant it in Settings → Island → Permissions.",
                DynamicIslandState.ERROR
            )
            voiceSessionActive = false
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showExpandedMessage("Voice recognition is unavailable on this device. Type in Marcus instead.", DynamicIslandState.ERROR)
            voiceSessionActive = false
            return
        }
        stopListeningInternal()
        listenMode = ListenMode.ONE_SHOT
        setUiState(DynamicIslandState.LISTENING)
        statusText.text = "Listening, my lord."
        detailText.text = "Speak now — a short pause finishes your command."
        scheduleSilenceFollowUp()
        createRecognizer(wakeMode = false)
    }

    private fun startWakeRecognizer() {
        if (!wakeSessionActive || isMuted()) return
        if (!hasMicPermission() || !SpeechRecognizer.isRecognitionAvailable(this)) {
            showExpandedMessage(
                "Wake listening needs microphone access, my lord. Grant it in Settings → Island.",
                DynamicIslandState.ERROR
            )
            wakeSessionActive = false
            themeConfig.islandWakeListening = false
            updateWakeButton()
            return
        }
        stopListeningInternal()
        listenMode = ListenMode.WAKE
        voiceSessionActive = true
        sessionUnresolved = true
        setUiState(DynamicIslandState.LISTENING)
        if (!::statusText.isInitialized) return
        statusText.text = if (expanded) "Wake listening — say Hey Marcus" else "Hey Marcus"
        if (expanded) detailText.text = "Wake listening is on. Say “Hey Marcus” followed by your command."
        scheduleSilenceFollowUp()
        createRecognizer(wakeMode = true)
    }

    private fun createRecognizer(wakeMode: Boolean) {
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { wakeFailureCount = 0 }
                    override fun onBeginningOfSpeech() {
                        cancelSilenceFollowUp()
                        if (listenMode == ListenMode.ONE_SHOT) statusText.text = "Listening, my lord."
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        waveform.setLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        if (listenMode == ListenMode.ONE_SHOT) {
                            setUiState(DynamicIslandState.THINKING)
                            statusText.text = "Thinking…"
                        }
                    }

                    override fun onError(error: Int) {
                        val wasWake = listenMode == ListenMode.WAKE
                        stopListeningInternal()
                        if (wasWake && wakeSessionActive && !isMuted()) {
                            // Visible, throttled restart — never a silent busy loop.
                            handler.postDelayed(wakeRestartRunnable, 250)
                            return
                        }
                        if (listenMode == ListenMode.ONE_SHOT || wasWake) {
                            // Handled below with listenMode already reset.
                        }
                        if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_NO_MATCH
                        ) {
                            showExpandedMessage(
                                "I did not catch that, my lord. Tap Talk to try again.",
                                DynamicIslandState.ERROR
                            )
                            scheduleSilenceFollowUp()
                        } else {
                            showExpandedMessage(
                                "Voice recognition stopped (error $error), my lord. Tap Talk to retry.",
                                DynamicIslandState.ERROR
                            )
                        }
                        if (wakeSessionActive && !isMuted()) {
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
                        cancelSilenceFollowUp()
                        if (spoken.isEmpty()) {
                            if (mode == ListenMode.WAKE && wakeSessionActive) {
                                handler.postDelayed(wakeRestartRunnable, 250)
                            } else {
                                showExpandedMessage("No speech was returned, my lord.", DynamicIslandState.ERROR)
                                scheduleSilenceFollowUp()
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
                        if (listenMode != ListenMode.WAKE) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        if (text.isBlank() || !IntentRouter.containsWakePhrase(text)) return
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
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, wakeMode)
                    putExtra("android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 1800L)
                }
                startListening(intent)
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Voice recognizer could not start: ${e.message}")
            showExpandedMessage("Voice could not start, my lord. Type in Marcus instead.", DynamicIslandState.ERROR)
            stopListeningInternal()
        }
    }

    private fun handleWakeTranscript(transcript: String) {
        cancelSilenceFollowUp()
        val after = IntentRouter.afterWakePhrase(transcript)
        setUiState(DynamicIslandState.WAKE_DETECTED)
        if (after.isBlank()) {
            statusText.text = MarcusPersonaEngine.spokenLine(MarcusPersonaEngine.SpokenLine.HERE)
            detailText.text = "I am here, my lord. What shall I do?"
            MarcusVoiceEngine.speak(applicationContext, statusText.text.toString(), OperatorProfileStore(applicationContext).profile.language)
            handler.postDelayed({
                if (wakeSessionActive && !isMuted() && listenMode == ListenMode.NONE) {
                    startOneShotRecognizer()
                }
            }, 1_100)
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
            sessionActive = voiceSessionActive,
            unresolved = sessionUnresolved,
            alreadySpokenThisSession = followUpSpokenThisSession
        )
        if (!should) return
        cancelSilenceFollowUp()
        followUpSpokenThisSession = true
        setUiState(DynamicIslandState.SPEAKING)
        val line = MarcusPersonaEngine.stillHereLine()
        statusText.text = line
        detailText.text = "Tap Talk to continue, or Stop to end the session."
        MarcusVoiceEngine.speak(
            applicationContext, line,
            OperatorProfileStore(applicationContext).profile.language
        )
        handler.postDelayed({
            if (voiceSessionActive && uiState == DynamicIslandState.SPEAKING) {
                setUiState(DynamicIslandState.WAITING)
            }
        }, 3_500)
    }

    // ------------------------------------------------------------ command flow

    private fun submitCommand(command: String, source: String) {
        if (busy) return
        busy = true
        cancelAutoCollapse()
        cancelSilenceFollowUp()
        val id = ExecutionStore.begin(command, AutonomyMode.AUTO, "Island $source")
        latestEntryId = id
        latestOutcome = null
        confirmArmed = false
        setUiState(DynamicIslandState.EXECUTING)
        statusText.text = "Working…"
        detailText.text = "Waiting for an actual result, my lord."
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
                if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted() &&
                    uiState != DynamicIslandState.RESULT && uiState != DynamicIslandState.ERROR
                ) {
                    handler.postDelayed(wakeRestartRunnable, 250)
                }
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
        if (resolved) voiceSessionActive = false
        if ((outcome.state == CommandState.APPROVAL || outcome.state == CommandState.QUEUED) && !expanded) {
            expandIsland()
        }
        setUiState(if (outcome.state == CommandState.ERROR || outcome.state == CommandState.FAILED ||
            outcome.state == CommandState.LOCAL_FAILED || outcome.state == CommandState.SANDBOX_FAILED
        ) DynamicIslandState.ERROR else DynamicIslandState.RESULT)
        statusText.text = friendlyStatusLabel(outcome.state)
        detailText.text = outcome.message
        updateApprovalRow(outcome)
        if (outcome.state != CommandState.APPROVAL && outcome.state != CommandState.QUEUED) {
            scheduleAutoCollapse()
        }
    }

    private fun observeExecution() {
        scope.launch {
            ExecutionStore.entries.collect { entries ->
                val latest = entries.firstOrNull()
                latestEntryId = latest?.id
                latestOutcome = latest?.outcome
                if (expanded) updateLatestReceipt()
            }
        }
    }

    private fun updateLatestReceipt() {
        if (!::detailText.isInitialized) return
        val outcome = latestOutcome
        val entry = ExecutionStore.entries.value.firstOrNull { it.id == latestEntryId }
        when {
            outcome != null -> {
                if (uiState == DynamicIslandState.RESULT || uiState == DynamicIslandState.ERROR ||
                    uiState == DynamicIslandState.WAITING
                ) {
                    statusText.text = friendlyStatusLabel(outcome.state)
                    detailText.text = outcome.message
                    if (expanded) fitDetailHeight()
                }
                updateApprovalRow(outcome)
            }
            entry != null -> {
                if (uiState == DynamicIslandState.WAITING) {
                    detailText.text = "Working on: ${entry.prompt}"
                }
            }
        }
    }

    private fun updateApprovalRow(outcome: CommandOutcome?) {
        if (!::approvalRow.isInitialized) return
        if (!expanded || outcome == null) {
            approvalRow.visibility = View.GONE
            return
        }
        when (outcome.state) {
            CommandState.APPROVAL -> {
                approvalRow.visibility = View.VISIBLE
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
            detailText.maxLines = 16
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        detailText.maxLines = 6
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
            detailText.maxLines = 12
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        detailText.maxLines = 6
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
        statusText.text = if (approve) "Approving…" else "Cancelling…"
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
            }
        }
    }

    // -------------------------------------------------------------- controls

    private fun toggleWakeSession() {
        if (isMuted()) {
            showExpandedMessage("Voice is muted, my lord. Turn off Mute first.", DynamicIslandState.ERROR)
            return
        }
        if (wakeSessionActive) {
            wakeSessionActive = false
            themeConfig.islandWakeListening = false
            if (listenMode == ListenMode.WAKE) stopListeningInternal()
            cancelSilenceFollowUp()
            voiceSessionActive = false
            updateWakeButton()
            refreshCompactStatus()
            if (expanded) {
                setUiState(DynamicIslandState.WAITING)
                statusText.text = "Wake listening off"
            }
        } else {
            if (!hasMicPermission()) {
                showExpandedMessage(
                    "Microphone permission is needed, my lord. Grant it in Settings → Island → Permissions.",
                    DynamicIslandState.ERROR
                )
                return
            }
            wakeSessionActive = true
            themeConfig.islandWakeListening = true
            updateWakeButton()
            startWakeRecognizer()
        }
    }

    private fun toggleGlobalMute() {
        val nowMuted = !themeConfig.globalMicMuted
        themeConfig.globalMicMuted = nowMuted
        updateMuteButton()
        if (nowMuted) {
            emergencyStopVoiceSession(keepWakePreference = false)
            themeConfig.globalMicMuted = true
            updateMuteButton()
            refreshCompactStatus()
            if (expanded) {
                setUiState(DynamicIslandState.ERROR)
                statusText.text = "Muted"
                detailText.text = "Microphone is muted. Tap Mute to turn voice back on, my lord."
            }
        } else {
            refreshCompactStatus()
            if (expanded) {
                setUiState(DynamicIslandState.WAITING)
                statusText.text = "Voice on"
                detailText.text = "Voice is on, my lord. Tap Talk to speak."
                if (themeConfig.islandWakeListening) {
                    wakeSessionActive = true
                    startWakeRecognizer()
                }
            }
        }
    }

    /** Emergency stop: recognition, TTS, proactive timer and wake session halt now. */
    private fun emergencyStopVoiceSession(keepWakePreference: Boolean = true) {
        cancelSilenceFollowUp()
        cancelAutoCollapse()
        handler.removeCallbacks(wakeRestartRunnable)
        stopListeningInternal()
        MarcusVoiceEngine.stop(applicationContext)
        voiceSessionActive = false
        sessionUnresolved = false
        followUpSpokenThisSession = false
        if (!keepWakePreference) {
            wakeSessionActive = false
            themeConfig.islandWakeListening = false
        }
        updateWakeButton()
        if (expanded) {
            setUiState(DynamicIslandState.WAITING)
            statusText.text = "Stopped"
            detailText.text = "Voice session stopped, my lord."
        } else {
            setUiState(DynamicIslandState.IDLE)
            refreshCompactStatus()
        }
    }

    private fun updateWakeButton() {
        if (!::wakeButton.isInitialized) return
        wakeButton.text = if (wakeSessionActive) "Wake on" else "Wake off"
    }

    private fun updateMuteButton() {
        if (!::muteButton.isInitialized) return
        muteButton.text = if (isMuted()) "Unmute" else "Mute"
    }

    private fun showExpandedMessage(message: String, state: DynamicIslandState) {
        if (!expanded) expandIsland()
        setUiState(state)
        statusText.text = when (state) {
            DynamicIslandState.ERROR -> "Needs attention"
            else -> "Ready"
        }
        detailText.visibility = View.VISIBLE
        detailText.text = message
        if (state == DynamicIslandState.ERROR) scheduleAutoCollapse(6_000)
    }

    private fun openConsole() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startActivity(intent) }
        collapseIsland()
    }

    // ------------------------------------------------------------------ helpers

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun font(resource: Int): Typeface =
        ResourcesCompat.getFont(this, resource) ?: Typeface.DEFAULT

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Marcus Dynamic Island", NotificationManager.IMPORTANCE_LOW).apply {
                description = "User-initiated floating Marcus controls"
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
            .setContentText("Tap the top capsule to talk. Say Hey Marcus when wake listening is on.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "User-initiated top capsule. Android may restrict or stop background work; " +
                        "voice and actions still require their normal permissions and approvals."
                )
            )
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOnlyAlertOnce(true)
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
        if (::auraOrb.isInitialized) auraOrb.stopAura()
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
     * Spotify-style mini equalizer: four rounded bars in the Marcus green,
     * animated while listening/thinking/speaking and resting low when idle.
     * Level comes from recognizer RMS when available.
     */
    private class WaveformView(context: Context) : View(context) {

        enum class Mode { IDLE, LISTENING, THINKING, SPEAKING, ERROR }

        private var mode = Mode.IDLE
        private var phase = 0f
        private var rmsLevel = 0.35f

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 820
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { animation ->
                phase = animation.animatedValue as Float
                invalidate()
            }
        }

        fun setMode(newMode: Mode) {
            if (mode == newMode) return
            mode = newMode
            if (newMode == Mode.IDLE || newMode == Mode.ERROR) {
                animator.cancel()
                phase = 0f
            } else if (!animator.isStarted) {
                animator.start()
            }
            invalidate()
        }

        fun setLevel(level: Float) {
            rmsLevel = level.coerceIn(0f, 1f)
            if (mode == Mode.LISTENING) invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val barCount = 4
            val totalWidth = width.toFloat()
            val slot = totalWidth / barCount
            val barWidth = slot * 0.5f
            val centerY = height / 2f
            val maxHalf = height * 0.46f
            for (index in 0 until barCount) {
                val wave = abs(sin((phase * 6.283f) + index * 1.35f))
                val heightFraction = when (mode) {
                    Mode.IDLE -> 0.22f + index * 0.06f
                    Mode.ERROR -> 0.32f
                    Mode.THINKING -> 0.28f + wave * 0.55f
                    Mode.SPEAKING -> 0.32f + wave * 0.66f
                    Mode.LISTENING -> (0.26f + wave * 0.48f) * (0.55f + rmsLevel * 0.8f)
                }
                val halfHeight = (maxHalf * heightFraction.coerceIn(0.08f, 1f)).coerceAtLeast(1.5f)
                val left = slot * index + (slot - barWidth) / 2f
                paint.color = when (mode) {
                    Mode.ERROR -> Color.rgb(248, 113, 113)
                    Mode.IDLE -> Color.rgb(122, 122, 130)
                    else -> Color.rgb(3, 236, 93)
                }
                paint.alpha = if (mode == Mode.IDLE) 200 else 245
                canvas.drawRoundRect(
                    left, centerY - halfHeight, left + barWidth, centerY + halfHeight,
                    barWidth / 2f, barWidth / 2f, paint
                )
            }
            paint.alpha = 255
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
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
            startAura()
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
            //    segments whose alpha follows the distance from the sweep head
            //    (pure Canvas — works on API 24+, no shader matrix needed).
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
