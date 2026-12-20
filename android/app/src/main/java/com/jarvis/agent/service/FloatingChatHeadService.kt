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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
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
    private lateinit var pillArt: ImageView
    private lateinit var pillTitle: TextView
    private lateinit var statusText: TextView
    private lateinit var detailText: TextView
    private lateinit var controlsRow: LinearLayout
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

        val compactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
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

        detailText = TextView(this).apply {
            textSize = 12f
            typeface = font(R.font.geist)
            setTextColor(ASH)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        capsule.addView(detailText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
            visibility = View.GONE
        }
        talkButton = pillButton("Talk", primary = true).apply {
            setOnClickListener { beginVoiceSession() }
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
        addRowButtons(controlsRow, listOf(talkButton, wakeButton, muteBtn, openBtn, stopBtn))
        capsule.addView(controlsRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        approvalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
            visibility = View.GONE
        }
        approveButton = pillButton("Approve", primary = true).apply {
            setOnClickListener { onApproveClicked() }
        }
        cancelButton = pillButton("Cancel").apply {
            setOnClickListener { onCancelClicked() }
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
     * top gloss and a hairline light border — no coloured neon stroke.
     */
    private fun capsuleBackground(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(Color.argb(252, 20, 20, 24), Color.argb(252, 9, 9, 11))
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(20).toFloat()
        setStroke(dp(1), Color.argb(38, 255, 255, 255))
    }

    private fun pillButton(text: String, primary: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 11f
        typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
        setTextColor(if (primary) Color.rgb(4, 12, 6) else IVORY)
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(if (primary) Color.rgb(3, 236, 93) else Color.rgb(28, 28, 32))
            if (!primary) setStroke(dp(1), Color.argb(38, 255, 255, 255))
        }
        setPadding(dp(6), dp(8), dp(6), dp(8))
        minHeight = dp(38)
        isClickable = true
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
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

    private fun morphTo(targetWidthPx: Int, targetHeightPx: Int, targetYPx: Int) {
        val startWidth = windowParams.width.coerceAtLeast(dp(44))
        val startHeight = if (windowParams.height > 0) windowParams.height else rootView.measuredHeight.coerceAtLeast(dp(44))
        val startY = windowParams.y
        morphAnimator?.cancel()
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 270
            interpolator = OvershootInterpolator(0.7f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                windowParams.width = (startWidth + (targetWidthPx - startWidth) * fraction).roundToInt()
                windowParams.height = (startHeight + (targetHeightPx - startHeight) * fraction).roundToInt()
                windowParams.y = (startY + (targetYPx - startY) * fraction).roundToInt()
                runCatching { windowManager.updateViewLayout(rootView, windowParams) }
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
        lastIslandActivityMs = SystemClock.uptimeMillis()
        if (::capsule.isInitialized) capsule.setPadding(dp(14), dp(9), dp(14), dp(9))
        if (::statusText.isInitialized) statusText.visibility = View.VISIBLE
        if (::waveform.isInitialized) waveform.layoutParams.width = dp(24)
        handler.removeCallbacks(idleCollapseRunnable)
        handler.postDelayed(idleCollapseRunnable, 700)
        setUiState(DynamicIslandState.EXPANDING)
        detailText.visibility = View.VISIBLE
        controlsRow.visibility = View.VISIBLE
        updateWakeButton()
        updateMuteButton()
        updateLatestReceipt()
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

    private fun collapseIsland() {
        if (!expanded && uiState == DynamicIslandState.IDLE) return
        setUiState(DynamicIslandState.COLLAPSING)
        handler.removeCallbacks(idleCollapseRunnable)
        if (::capsule.isInitialized) capsule.setPadding(dp(8), dp(5), dp(8), dp(5))
        if (::statusText.isInitialized) statusText.visibility = View.VISIBLE
        if (::waveform.isInitialized) waveform.layoutParams.width = dp(20)
        cancelAutoCollapse()
        cancelSilenceFollowUp()
        if (listenMode == ListenMode.ONE_SHOT) stopListeningInternal()
        voiceSessionActive = false
        expanded = false
        detailText.visibility = View.GONE
        controlsRow.visibility = View.GONE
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
        waveform.setMode(
            when (state) {
                DynamicIslandState.LISTENING, DynamicIslandState.WAKE_DETECTED -> WaveformView.Mode.LISTENING
                DynamicIslandState.SPEAKING -> WaveformView.Mode.SPEAKING
                DynamicIslandState.THINKING, DynamicIslandState.EXECUTING -> WaveformView.Mode.THINKING
                DynamicIslandState.ERROR -> WaveformView.Mode.ERROR
                else -> WaveformView.Mode.IDLE
            }
        )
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
            }
            CommandState.QUEUED -> {
                approvalRow.visibility = View.VISIBLE
                approveButton.visibility = View.GONE
                cancelButton.visibility = View.VISIBLE
                cancelButton.text = if (confirmArmed && !confirmApprove) "Confirm cancel" else "Cancel queued"
            }
            else -> approvalRow.visibility = View.GONE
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
            detailText.maxLines = 8
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        detailText.maxLines = 4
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
            detailText.maxLines = 6
            updateApprovalRow(outcome)
            return
        }
        confirmArmed = false
        detailText.maxLines = 4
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

}
