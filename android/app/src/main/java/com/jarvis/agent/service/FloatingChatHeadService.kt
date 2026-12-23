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
import android.graphics.SweepGradient
import android.graphics.LinearGradient
import android.graphics.Path
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.media.AudioManager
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
import android.view.HapticFeedbackConstants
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
import com.jarvis.agent.service.island.CoreOrbView
import com.jarvis.agent.service.island.DynamicIslandPositionManager
import com.jarvis.agent.service.island.IslandMood
import com.jarvis.agent.service.island.IslandPalette
import com.jarvis.agent.service.island.IslandWaveView
import com.jarvis.agent.service.island.LogoIntroView
import com.jarvis.agent.service.island.CompanionVideoView
import com.jarvis.agent.service.island.IntentRouter
import com.jarvis.agent.service.island.SherpaWakeEngine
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
import kotlin.math.cos

/** Unified Dynamic Island presentation/session states. */
enum class DynamicIslandState {
    IDLE, WAKE_DETECTED, EXPANDING, LISTENING, THINKING, SPEAKING,
    EXECUTING, WAITING, RESULT, ERROR, COLLAPSING
}

/**
 * Project Marcus — top-anchored Dynamic Island overlay (v3.8 cinematic redesign).
 *
 * v3.8 is a visual-only pass: every shape is now a lit 3D object — a glass
 * Marcus core (bloom, plasma, Fresnel rim, lens streak), a bevelled OLED nudge
 * with a rotating light-sweep rim and voice-reactive waveform, and an expanded
 * panel with a drifting nebula, orbit-ringed hero core and cascading entrance.
 * Gestures, voice, approvals and geometry are unchanged.
 *
 * Three shapes, one morphing window:
 *
 *  - **DOT** (default): a single glowing point resting at the top edge. It is
 *    completely silent: it never speaks on its own.
 *  - **CAPSULE**: iPhone/Spotify-nudge proportion (≈126×38dp) with the Marcus
 *    artwork on the left, a short state word, and ONE control on the right:
 *    a mic (tap = global mute toggle) that becomes a stop square while Marcus
 *    is speaking (tap = silence).
 *  - **EXPANDED**: touching the dot or capsule (or swiping down on the capsule)
 *    opens the clean agent panel immediately — companion, live state, transcript
 *    / answer / approval buttons only. Swipe UP on the panel folds it back to
 *    the dot; a finished turn leaves the panel open until the user swipes it up.
 *
 * Voice honesty: wake listening uses `SpeechRecognizer` in a user-started
 * foreground-service session. SpeechRecognizer offers **no** guaranteed
 * always-on background hotword detection; it requires the island session the
 * user started (visible dot/capsule + system mic indicator), and every restart
 * is visible in the capsule state. There is no hidden recording. A wake phrase
 * without a command stays silent (nothing forms, nothing is spoken); only a
 * phrase followed by a real command acts.
 */
class FloatingChatHeadService : Service() {

    private enum class IslandMode { DOT, CAPSULE, EXPANDED }
    private enum class ListenMode { NONE, ONE_SHOT, WAKE }

    private lateinit var windowManager: WindowManager
    private lateinit var rootView: FrameLayout
    private lateinit var capsule: LinearLayout
    private lateinit var dotView: CoreOrbView
    private lateinit var auraOrb: AuraOrbView
    private lateinit var auraRim: AuraOrbView
    private lateinit var logoIntro: LogoIntroView
    /** True while DOT → CAPSULE should play the cinematic logo intro. */
    private var introPending = false
    private var micForeground = false
    private lateinit var expandedHeader: LinearLayout
    private lateinit var heroOrb: CoreOrbView
    private lateinit var companion: CompanionVideoView
    private lateinit var diagRow: LinearLayout
    private lateinit var diagMic: TextView
    private lateinit var diagService: TextView
    private lateinit var diagWake: TextView
    private var wakeRecognizerReady = false
    private var lastRecognizerError = 0
    private var lastRecognizerErrorMs = 0L
    private lateinit var heroTitle: TextView
    private lateinit var heroState: TextView
    private lateinit var heroWave: IslandWaveView
    private lateinit var compactWave: IslandWaveView
    private lateinit var compactRow: LinearLayout
    private lateinit var detailScroll: ScrollView
    private lateinit var detailText: TextView
    private lateinit var approvalRow: LinearLayout
    private lateinit var capsuleLabel: TextView
    private lateinit var controlIcon: ControlIconView
    private lateinit var pillArt: CoreOrbView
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

    /** Offline keyword spotter: no recognizer session, so no system beep. */
    private var sherpaWake: SherpaWakeEngine? = null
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

    /**
     * A wake word opened this turn and nothing has been said yet. Used to greet
     * the user instead of folding silently when no command follows.
     */
    private var wakeTurnOpen = false

    /** Last moment the microphone actually carried something (speech or noise). */
    private var lastVoiceActivityMs = 0L

    /**
     * Bumped for every recogniser we create. Callbacks from an older (already
     * destroyed) recogniser are ignored, so a wake hit that switches to a
     * one-shot session can never submit the same words twice.
     */
    private var recognizerGeneration = 0

    /** While speaking the panel never folds; this re-checks in case TTS callbacks fail. */
    private val speakingFallbackRunnable = Runnable {
        if (uiState == DynamicIslandState.SPEAKING && !MarcusVoiceEngine.isSpeaking()) {
            onSpeakingChanged(false)
        }
    }

    /** Idle-in-expanded/capsule guard: 5s without activity folds back to the dot. */
    private val idleCheckRunnable = object : Runnable {
        override fun run() {
            if (islandMode == IslandMode.DOT || islandMode == IslandMode.EXPANDED) return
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

    /** 10s of one-shot listening with nothing said → back to the resting dot. */
    private val silenceDotRunnable: Runnable = object : Runnable {
        override fun run() {
            if (islandMode == IslandMode.DOT) return
            if (listenMode != ListenMode.ONE_SHOT || uiState != DynamicIslandState.LISTENING) return
            // Never cut a sentence in half: anything the mic picked up (speech or
            // noise) pushes the window out again, even if a callback was missed.
            val quietFor = SystemClock.uptimeMillis() - lastVoiceActivityMs
            if (quietFor < SILENCE_TO_DOT_MS) {
                handler.postDelayed(this, SILENCE_TO_DOT_MS - quietFor)
                return
            }
            stopListeningInternal()
            MarcusLogStore.append("Island: ${SILENCE_TO_DOT_MS / 1000}s silence → back to dot")
            goDot()
        }
    }
    private val silenceFollowUpRunnable = Runnable { fireSilenceFollowUp() }
    private var wakeFailureCount = 0

    /** True only when the user started the turn (tap / expand), never from wake noise. */
    private var userInitiatedSession = false

    /** Wake listening stays quiet until this uptime, so it never hears its own TTS tail. */
    private var wakeResumeAtMs = 0L

    /** Exponential backoff so a recognizer that keeps failing cannot busy-loop the battery. */
    private fun wakeBackoffMs(): Long =
        minOf(500L * (1L shl wakeFailureCount.coerceAtMost(6)), 30_000L)

    private val wakeRestartRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!wakeSessionActive || listenMode != ListenMode.NONE || isMuted()) return
            // Never open the mic while Marcus is speaking: the recognizer would
            // transcribe our own voice and re-trigger the wake path in a loop.
            if (MarcusVoiceEngine.isSpeaking()) return
            val cooldown = wakeResumeAtMs - SystemClock.uptimeMillis()
            if (cooldown > 0L) {
                handler.postDelayed(this, cooldown)
                return
            }
            handler.postDelayed(
                {
                    if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted() &&
                        !MarcusVoiceEngine.isSpeaking()
                    ) {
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

        /** "10 second kuch nhi bolne pr wapas point ban jayega." */
        const val SILENCE_TO_DOT_MS = 10_000L

        /**
         * Gap between wake-listening sessions. The platform recogniser beeps
         * every time a session opens, so restarting after 250ms made the phone
         * beep non-stop. Every wake restart now waits this long.
         */
        private const val WAKE_RESTART_MS = 900L

        /**
         * Length of one wake session before the service finalises it. One
         * session = one beep, so keeping it open means a quiet phone.
         */
        private const val WAKE_INPUT_SILENCE_MS = 12_000L

        private val IVORY = IslandPalette.IVORY
        private const val COMPACT_RADIUS_DP = 19f
        private const val EXPANDED_RADIUS_DP = 32f
        /** Keeps written text clear of the front camera at the top of the panel. */
        private const val EXPANDED_TOP_PAD_DP = 34
        private const val CONTROL_ICON_DP = 32
        private const val MUTED_HOLD_MS = 6_000L
        private const val WAKE_DEBOUNCE_MS = 1_500L

        /** Pause before wake listening resumes after TTS ends (never hears its own tail). */
        private const val WAKE_RESUME_AFTER_SPEECH_MS = 900L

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
        // Agar pehle wala run cue-mute ke beech mein mar gaya tha to streams restore.
        WakeCueMute.recover(this)
        ExecutionStore.init(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startIslandForeground()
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

    /**
     * Runs the island as a microphone foreground service when the mic is granted.
     * Android 11+ silences background mic capture (including SpeechRecognizer,
     * which records on our behalf) unless the app holds a microphone-type FGS —
     * without it "Hey Marcus" and tap-to-talk hear nothing while another app is open.
     */
    private fun startIslandForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMicPermission()) {
            var type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (Build.VERSION.SDK_INT >= 34) {
                type = type or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            try {
                startForeground(NOTIFICATION_ID, notification, type)
                micForeground = true
                refreshDiagnosticsSafe()
                return
            } catch (e: Exception) {
                MarcusLogStore.append("Island: microphone foreground not allowed (${e.javaClass.simpleName}); using standard mode")
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Island: foreground start failed: ${e.message}")
        }
    }

    /** Upgrades to the microphone FGS type once the mic permission exists (e.g. granted later). */
    private fun ensureMicForeground() {
        if (!micForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasMicPermission()) {
            startIslandForeground()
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
                    wakeResumeAtMs = 0L
                    startWakeRecognizer()
                } else {
                    wakeSessionActive = false
                    stopSherpaWake()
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
            clipChildren = true
            contentDescription = "Marcus Dynamic Island. Tap to talk. Tap the island to expand; swipe the panel up to close."
            setOnTouchListener(::handleIslandTouch)
        }

        // Back layer: drifting nebula + key light behind the translucent glass.
        auraOrb = AuraOrbView(this, front = false).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        rootView.addView(auraOrb)

        // Resting state: a single 3D glass point with bloom + lens streak.
        dotView = CoreOrbView(this, CoreOrbView.Style.DOT).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.VISIBLE
        }
        rootView.addView(dotView)

        capsule = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = capsuleBackground()
            setPadding(dp(9), dp(6), dp(6), dp(6))
            visibility = View.GONE
        }

        compactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        // Mini Marcus core on the left of the nudge.
        pillArt = CoreOrbView(this, CoreOrbView.Style.MINI).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(6) }
            contentDescription = "Marcus"
        }
        capsuleLabel = TextView(this).apply {
            text = "Marcus"
            textSize = 12f
            typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
            setTextColor(IVORY)
            letterSpacing = 0.01f
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactWave = IslandWaveView(this, bars = 5).apply {
            visibility = View.GONE
        }
        val labelSlot = FrameLayout(this).apply {
            addView(capsuleLabel, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL
            ))
            addView(compactWave, FrameLayout.LayoutParams(dp(26), dp(16), Gravity.CENTER_VERTICAL or Gravity.START))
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
            labelSlot,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4) }
        )
        compactRow.addView(controlIcon)
        capsule.addView(compactRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Expanded hero: 3D core with orbit rings, serif wordmark, live state, waveform.
        expandedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        heroOrb = CoreOrbView(this, CoreOrbView.Style.HERO).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        heroTitle = TextView(this).apply {
            text = "Marcus"
            textSize = 26f
            typeface = font(R.font.instrument_serif)
            setTextColor(IVORY)
            gravity = Gravity.CENTER
            includeFontPadding = false
            letterSpacing = -0.01f
            setShadowLayer(dp(10).toFloat(), 0f, 0f, Color.argb(120, 3, 236, 93))
        }
        heroState = TextView(this).apply {
            text = "READY"
            textSize = 9.5f
            typeface = font(R.font.ibm_plex_mono_medium)
            letterSpacing = 0.32f
            setTextColor(IslandPalette.EMERALD)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        heroWave = IslandWaveView(this, bars = 29).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // Simple expanded look: calm anime companion instead of the big orb.
        // Expanded = text-free: the companion video fills the whole panel as its
        // background (added to rootView behind the glass), only what you say and
        // Marcus's answers are written on top.
        companion = CompanionVideoView(this).apply {
            keepAspect = false
            cornerPx = dp(EXPANDED_RADIUS_DP.toInt()).toFloat()
            visibility = View.GONE
        }
        // Live listening diagnostics: mic permission · foreground service · wake listener.
        diagRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        diagMic = diagChip()
        diagService = diagChip()
        diagWake = diagChip()
        listOf(diagMic, diagService, diagWake).forEachIndexed { i, chip ->
            diagRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (i > 0) leftMargin = dp(5) })
        }
        capsule.addView(expandedHeader, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Expanded agent content: live transcript / answer / receipts (scrollable).
        detailScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18))
            visibility = View.GONE
        }
        detailText = TextView(this).apply {
            textSize = 15f
            typeface = font(R.font.geist)
            setTextColor(Color.rgb(244, 244, 248))
            setLineSpacing(0f, 1.28f)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(4), dp(6), dp(2))
            setShadowLayer(dp(6).toFloat(), 0f, dp(1).toFloat(), Color.argb(200, 0, 0, 0))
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
            setPadding(0, dp(14), 0, 0)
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
            companion,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        rootView.addView(
            capsule,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        )

        // Front layer: rotating light-sweep rim + burst ring, above the glass.
        auraRim = AuraOrbView(this, front = true).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        rootView.addView(auraRim)

        // Topmost: cinematic Marcus logo intro played as the point opens into the nudge.
        logoIntro = LogoIntroView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            landingPoint = landing@{
                if (pillArt.width == 0) return@landing null
                android.graphics.PointF(
                    capsule.left + compactRow.left + pillArt.left + pillArt.width / 2f,
                    capsule.top + compactRow.top + pillArt.top + pillArt.height / 2f
                )
            }
        }
        rootView.addView(logoIntro)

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
                if (index > 0) leftMargin = dp(8)
            })
        }
    }

    /**
     * Cinematic glass: deep OLED gradient body, a top bevel key-light, and a
     * bottom inner shade so the island reads as a physical 3D object. The rim is
     * drawn live by the front [AuraOrbView] (rotating light sweep). Expanded, the
     * body turns translucent so the drifting nebula glows through from behind.
     */
    private fun capsuleBackground(radiusDp: Float = liveRadiusDp): android.graphics.drawable.Drawable {
        val expandedLook = islandMode == IslandMode.EXPANDED
        val radiusPx = dp(radiusDp.toInt()).toFloat() + (radiusDp % 1f) * resources.displayMetrics.density
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (expandedLook) {
                intArrayOf(Color.argb(20, 10, 6, 22), Color.argb(120, 8, 5, 18), Color.argb(225, 4, 3, 10))
            } else {
                intArrayOf(Color.argb(255, 14, 14, 17), Color.argb(255, 3, 3, 4), Color.argb(255, 0, 0, 0))
            }
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
        }
        val bevel = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(if (expandedLook) 26 else 22, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Color.argb(0, 255, 255, 255)
            )
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
        }
        val shade = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Color.argb(0, 0, 0, 0),
                Color.argb(0, 0, 0, 0),
                Color.argb(if (expandedLook) 70 else 110, 0, 0, 0)
            )
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
        }
        val hairline = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (expandedLook) Color.argb(70, 168, 120, 255) else Color.argb(20, 255, 255, 255))
        }
        return LayerDrawable(arrayOf(body, bevel, shade, hairline))
    }

    private fun secondaryChipBackground(): android.graphics.drawable.Drawable {
        val glass = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(40, 255, 255, 255), Color.argb(14, 255, 255, 255))
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setStroke(dp(1), Color.argb(46, 255, 255, 255))
        }
        return glass
    }

    /** Tactile press feedback for capsule buttons (scale + dim, no ripple needed). */
    private fun buttonPressFeedback(): View.OnTouchListener = View.OnTouchListener { view, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).alpha(0.82f).setDuration(70).start()
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(160)
                .setInterpolator(OvershootInterpolator(2f)).start()
        }
        false
    }

    private fun pillButton(text: String, primary: Boolean = false): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 13f
        typeface = Typeface.create(font(R.font.geist), Typeface.BOLD)
        letterSpacing = 0.01f
        setTextColor(if (primary) Color.rgb(3, 12, 8) else IVORY)
        background = if (primary) {
            val fill = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(
                IslandPalette.EMERALD, Color.rgb(16, 230, 170), IslandPalette.CYAN
            )).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
            }
            val gloss = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(
                Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(40, 0, 0, 0)
            )).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), Color.argb(140, 220, 255, 240))
            }
            LayerDrawable(arrayOf(fill, gloss))
        } else {
            secondaryChipBackground()
        }
        setPadding(dp(14), dp(11), dp(14), dp(11))
        minHeight = dp(44)
        isClickable = true
        isFocusable = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    // ------------------------------------------------------------------ gestures

    /**
     * Touch = open the clean expanded agent panel (dot/capsule, one tap); swipe
     * DOWN also expands it, swipe UP on the panel folds back to the dot. The
     * mic/stop control is a real child view with its own click listener, so its
     * taps never reach this handler.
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
                if (!gestureConsumed) {
                    val dy = event.rawY - touchDownY
                    when (islandMode) {
                        // Resting dot: no swipe — only a tap or the wake word opens it.
                        IslandMode.DOT -> Unit
                        // Nudge: opens only on a tap (no swipe).
                        IslandMode.CAPSULE -> Unit
                        // Expanded: a swipe up folds it back into the Dynamic Island.
                        IslandMode.EXPANDED -> if (dy < -dp(22)) {
                            gestureConsumed = true
                            handler.post { setCapsule(fromUserSwipe = true) }
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!gestureConsumed) {
                    val dx = abs(event.rawX - touchDownX)
                    val dy = abs(event.rawY - touchDownY)
                    val dt = SystemClock.uptimeMillis() - touchDownMs
                    // DOT / CAPSULE: any touch (not a drag) opens the panel, no
                    // long-press or swipe required. EXPANDED keeps the short-tap
                    // window for starting a voice turn.
                    val tapSlopHit = dx < dp(14) && dy < dp(12)
                    if (tapSlopHit && (islandMode != IslandMode.EXPANDED || dt < 400)) {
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
            // Resting point: a tap (like the wake word) turns it into the
            // Dynamic Island nudge and starts listening. It never expands directly.
            IslandMode.DOT -> beginVoiceSession()
            // Only a tap on the Dynamic Island opens the panel; the mic/stop
            // control keeps its own tap target for mute / silence.
            IslandMode.CAPSULE -> expandIsland()
            // Already open: the panel never folds by itself; a tap only starts
            // a turn when nothing is pending, speaking or already listening.
            IslandMode.EXPANDED -> {
                val approvalVisible = approvalRow.visibility == View.VISIBLE
                when {
                    approvalVisible -> Unit
                    MarcusVoiceEngine.isSpeaking() -> stopSpeaking()
                    listenMode == ListenMode.ONE_SHOT -> Unit
                    else -> beginVoiceSession()
                }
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
        voiceSessionActive = false
        userInitiatedSession = false
        sessionUnresolved = false
        cancelSilenceFollowUp()
        handler.removeCallbacks(speakingFallbackRunnable)
        MarcusVoiceEngine.stop(applicationContext)
        wakeResumeAtMs = SystemClock.uptimeMillis() + WAKE_RESUME_AFTER_SPEECH_MS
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
        val textWidthPx = (expandedWidthPx - dp(16) * 2 - dp(8)).coerceAtLeast(dp(140))
        detailText.measure(
            View.MeasureSpec.makeMeasureSpec(textWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentPx = detailText.measuredHeight + detailText.paddingTop + detailText.paddingBottom
        val approvalPx = if (::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE) dp(72) else 0
        val maxPx = if (approvalPx > 0) dp(200)
            else (expandedFifthPx() - dp(EXPANDED_TOP_PAD_DP) - dp(14)).coerceAtLeast(dp(60))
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
                    auraOrb.cornerDp = liveRadiusDp
                    auraRim.cornerDp = liveRadiusDp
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

    /** Expanded panel = one fifth of the screen (taller only while approval buttons show). */
    private fun expandedFifthPx(): Int {
        val screenH = geometry?.displayHeightPx ?: resources.displayMetrics.heightPixels
        return (screenH / 5).coerceAtLeast(dp(140))
    }

    private fun measureExpandedHeight(): Int {
        val fifth = expandedFifthPx()
        if (::capsule.isInitialized) capsule.minimumHeight = fifth
        val widthPx = geometry?.geometry?.expandedWidthPx ?: windowParams.width
        rootView.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val approvalShown = ::approvalRow.isInitialized && approvalRow.visibility == View.VISIBLE
        return if (approvalShown) rootView.measuredHeight.coerceAtLeast(fifth) else fifth
    }

    // ------------------------------------------------------------------- modes

    /**
     * Applies visibility, padding, background and window size for the current
     * mode. Shared by the initial DOT state and every transition.
     */
    private fun applyModeChrome(animated: Boolean) {
        if (!::capsule.isInitialized || !::dotView.isInitialized || !::logoIntro.isInitialized) return
        val geo = geometry ?: return
        val expandedLook = islandMode == IslandMode.EXPANDED
        syncMoods()
        when (islandMode) {
            IslandMode.DOT -> {
                introPending = false
                logoIntro.stop()
                capsule.visibility = View.GONE
                dotView.visibility = View.VISIBLE
                auraOrb.visibility = View.GONE
                auraOrb.stopAura()
                auraRim.visibility = View.GONE
                auraRim.stopAura()
                expandedHeader.visibility = View.GONE
                companion.visibility = View.GONE
                detailScroll.visibility = View.GONE
                approvalRow.visibility = View.GONE
                if (animated) reveal(dotView, 120, fromScale = 0.2f, durationMs = 520) else settle(dotView)
            }
            IslandMode.CAPSULE -> {
                dotView.visibility = View.GONE
                capsule.visibility = View.VISIBLE
                capsule.setPadding(dp(7), dp(3), dp(4), dp(3))
                capsule.gravity = Gravity.NO_GRAVITY
                capsule.minimumHeight = 0
                capsule.background = capsuleBackground(if (animated) liveRadiusDp else COMPACT_RADIUS_DP)
                compactRow.visibility = View.VISIBLE
                expandedHeader.visibility = View.GONE
                if (companion.visibility == View.VISIBLE) {
                    companion.animate().alpha(0f).setDuration(160).withEndAction { companion.visibility = View.GONE }.start()
                }
                detailScroll.visibility = View.GONE
                approvalRow.visibility = View.GONE
                auraOrb.visibility = View.GONE
                auraOrb.stopAura()
                auraRim.compact = true
                auraRim.cornerDp = if (animated) liveRadiusDp else COMPACT_RADIUS_DP
                auraRim.visibility = View.VISIBLE
                auraRim.startAura()
                if (animated && introPending) {
                    // Cinematic logo intro: flare → emblem title card → flies into the
                    // mini core; the nudge content lands right behind it.
                    introPending = false
                    logoIntro.mood = currentMood()
                    runCatching { logoIntro.play() }.onFailure {
                        MarcusLogStore.append("Island intro skipped: ${it.message}")
                    }
                    val land = LogoIntroView.LANDING_MS
                    // Two soft taps: ignition, then the emblem landing in the core.
                    islandHaptic(strong = false)
                    handler.postDelayed({ islandHaptic(strong = true) }, land)
                    reveal(pillArt, land - 160, fromScale = 0.2f, durationMs = 520, overshoot = 2.2f)
                    reveal(capsuleLabel, land - 60, fromTranslateX = -dp(10).toFloat(), durationMs = 420)
                    reveal(compactWave, land - 60, fromScale = 0.4f, durationMs = 420)
                    reveal(controlIcon, land, fromScale = 0.3f, durationMs = 460, overshoot = 1.8f)
                } else if (animated) {
                    reveal(pillArt, 90, fromScale = 0.35f, durationMs = 480)
                    reveal(capsuleLabel, 150, fromTranslateX = -dp(6).toFloat())
                    reveal(compactWave, 150, fromScale = 0.6f)
                    reveal(controlIcon, 190, fromScale = 0.5f)
                } else {
                    listOf(pillArt, capsuleLabel, compactWave, controlIcon).forEach(::settle)
                }
                updateCapsuleChrome()
            }
            IslandMode.EXPANDED -> {
                introPending = false
                logoIntro.stop()
                handler.removeCallbacks(diagTicker)
                handler.post(diagTicker)
                dotView.visibility = View.GONE
                capsule.visibility = View.VISIBLE
                capsule.setPadding(dp(16), dp(EXPANDED_TOP_PAD_DP), dp(16), dp(12))
                capsule.gravity = Gravity.BOTTOM
                capsule.background = capsuleBackground(if (animated) liveRadiusDp else EXPANDED_RADIUS_DP)
                compactRow.visibility = View.GONE
                expandedHeader.visibility = View.GONE
                companion.animate().cancel()
                companion.alpha = 1f
                companion.visibility = View.VISIBLE
                detailScroll.visibility = if (detailText.text.isNotBlank()) View.VISIBLE else View.GONE
                auraOrb.compact = false
                auraRim.compact = false
                val corner = if (animated) liveRadiusDp else EXPANDED_RADIUS_DP
                auraOrb.cornerDp = corner
                auraRim.cornerDp = corner
                auraOrb.visibility = View.VISIBLE
                auraRim.visibility = View.VISIBLE
                auraOrb.alpha = if (animated) 0f else 1f
                auraRim.burst = 1f
                auraOrb.startAura()
                auraRim.startAura()
                auraOrb.animate().alpha(1f).setDuration(520).start()
                if (animated) {
                    // Cinematic entrance: the core blooms in, then title, state, wave and text cascade.
                    companion.playEntrance()
                    reveal(companion, 0, durationMs = 360)
                    reveal(detailScroll, 260, fromTranslateY = dp(8).toFloat())
                    reveal(approvalRow, 330, fromTranslateY = dp(10).toFloat())
                } else {
                    listOf(companion, detailScroll, approvalRow).forEach(::settle)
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
            if (islandMode == IslandMode.EXPANDED) {
                morphTo(targetWidth, targetHeight, targetY, OvershootInterpolator(0.9f), 460)
            } else if (islandMode == IslandMode.DOT) {
                morphTo(targetWidth, targetHeight, targetY, DecelerateInterpolator(2f), 300)
            } else {
                // Emerges out of the front camera: a springy stretch from the lens.
                morphTo(targetWidth, targetHeight, targetY, OvershootInterpolator(1.35f), 560)
            }
        } else {
            windowParams.width = targetWidth
            windowParams.height = targetHeight
            windowParams.y = targetY
            liveRadiusDp = radiusFor(islandMode)
            if (::capsule.isInitialized) capsule.background = capsuleBackground(liveRadiusDp)
            auraOrb.cornerDp = liveRadiusDp
            auraRim.cornerDp = liveRadiusDp
            runCatching { windowManager.updateViewLayout(rootView, windowParams) }
        }
        if (islandMode == IslandMode.CAPSULE) scheduleIdleCheck() else cancelIdleCheck()
    }

    private fun diagChip(): TextView = TextView(this).apply {
        textSize = 9f
        typeface = font(R.font.ibm_plex_mono_medium)
        letterSpacing = 0.04f
        includeFontPadding = false
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setTextColor(Color.argb(220, 236, 236, 240))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.argb(34, 255, 255, 255))
            setStroke(1, Color.argb(40, 255, 255, 255))
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private enum class Diag(val color: Int) {
        OK(Color.rgb(3, 236, 93)), WARN(Color.rgb(251, 191, 36)), BAD(Color.rgb(248, 113, 113)), OFF(Color.rgb(140, 140, 150))
    }

    private fun setDiag(chip: TextView, level: Diag, label: String, value: String) {
        val text = "● $label $value"
        val span = android.text.SpannableString(text)
        span.setSpan(android.text.style.ForegroundColorSpan(level.color), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span.setSpan(android.text.style.ForegroundColorSpan(Color.argb(140, 236, 236, 240)), 2, 2 + label.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        chip.text = span
        chip.contentDescription = "$label: $value"
    }

    private fun recognizerErrorName(code: Int): String = when (code) {
        1, 2 -> "network"
        3 -> "audio"
        4, 11 -> "server"
        5 -> "client"
        8 -> "busy"
        9 -> "no-perm"
        12, 13 -> "language"
        else -> "err $code"
    }

    private fun refreshDiagnosticsSafe() {
        try { refreshDiagnostics() } catch (_: Exception) {}
    }

    /** Live status of each link in the listening chain, so it's clear where hearing stops. */
    private fun refreshDiagnostics() {
        if (!::diagWake.isInitialized || !::themeConfig.isInitialized) return
        // 1 · Microphone permission.
        when {
            !hasMicPermission() -> setDiag(diagMic, Diag.BAD, "MIC", "denied")
            isMuted() -> setDiag(diagMic, Diag.WARN, "MIC", "muted")
            else -> setDiag(diagMic, Diag.OK, "MIC", "ok")
        }
        // 2 · Foreground service type (Android 10+ needs "microphone" to hear in background).
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> setDiag(diagService, Diag.OK, "FGS", "on")
            micForeground -> setDiag(diagService, Diag.OK, "FGS", "mic")
            else -> setDiag(diagService, Diag.WARN, "FGS", "no-mic")
        }
        // 3 · Wake-word listener.
        val recentError = lastRecognizerError != 0 && lastRecognizerError != 6 && lastRecognizerError != 7 &&
            SystemClock.uptimeMillis() - lastRecognizerErrorMs < 15_000
        when {
            !themeConfig.islandWakeListening -> setDiag(diagWake, Diag.OFF, "WAKE", "off")
            isMuted() -> setDiag(diagWake, Diag.OFF, "WAKE", "paused")
            !hasMicPermission() -> setDiag(diagWake, Diag.BAD, "WAKE", "no-mic")
            listenMode == ListenMode.WAKE && wakeRecognizerReady -> setDiag(diagWake, Diag.OK, "WAKE", "listening")
            listenMode == ListenMode.WAKE -> setDiag(diagWake, Diag.WARN, "WAKE", "starting")
            listenMode == ListenMode.ONE_SHOT || MarcusVoiceEngine.isSpeaking() -> setDiag(diagWake, Diag.OK, "WAKE", "busy")
            recentError -> setDiag(diagWake, Diag.BAD, "WAKE", recognizerErrorName(lastRecognizerError))
            wakeSessionActive -> setDiag(diagWake, Diag.WARN, "WAKE", "restarting")
            else -> setDiag(diagWake, Diag.BAD, "WAKE", "stopped")
        }
    }

    private val diagTicker = object : Runnable {
        override fun run() {
            refreshDiagnosticsSafe()
            if (islandMode == IslandMode.EXPANDED) handler.postDelayed(this, 1000)
        }
    }

    /** Animates a view in from a hidden starting pose (presentation only). */
    private fun islandHaptic(strong: Boolean) {
        runCatching {
            val c = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                if (strong) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CLOCK_TICK
            } else if (strong) HapticFeedbackConstants.VIRTUAL_KEY else HapticFeedbackConstants.CLOCK_TICK
            rootView.performHapticFeedback(c)
        }
    }

    private fun reveal(
        view: View,
        delayMs: Long,
        fromScale: Float = 1f,
        fromTranslateX: Float = 0f,
        fromTranslateY: Float = 0f,
        durationMs: Long = 380,
        overshoot: Float = 1.2f
    ) {
        view.animate().cancel()
        view.alpha = 0f
        view.scaleX = fromScale
        view.scaleY = fromScale
        view.translationX = fromTranslateX
        view.translationY = fromTranslateY
        view.animate()
            .alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(durationMs)
            .setInterpolator(OvershootInterpolator(overshoot))
            .start()
    }

    private fun settle(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    /** Maps the session state onto the visual mood of every island layer. */
    private fun currentMood(): IslandMood = when {
        uiState == DynamicIslandState.ERROR -> IslandMood.ERROR
        MarcusVoiceEngine.isSpeaking() || uiState == DynamicIslandState.SPEAKING -> IslandMood.SPEAKING
        isMuted() -> IslandMood.MUTED
        uiState == DynamicIslandState.LISTENING || uiState == DynamicIslandState.WAKE_DETECTED -> IslandMood.LISTENING
        uiState == DynamicIslandState.THINKING || uiState == DynamicIslandState.EXECUTING -> IslandMood.THINKING
        else -> IslandMood.IDLE
    }

    private fun syncMoods() {
        if (!::heroOrb.isInitialized || !::auraRim.isInitialized) return
        try {
            applyMoods()
        } catch (e: Exception) {
            MarcusLogStore.append("Island visuals skipped: ${e.message}")
        }
    }

    private fun applyMoods() {
        val mood = currentMood()
        dotView.mood = mood
        pillArt.mood = mood
        heroOrb.mood = mood
        companion.mood = mood
        heroWave.mood = mood
        compactWave.mood = mood
        auraOrb.mood = mood
        auraRim.mood = mood
        heroState.text = when (mood) {
            IslandMood.LISTENING -> "●  LISTENING"
            IslandMood.THINKING -> "●  THINKING"
            IslandMood.SPEAKING -> "●  SPEAKING"
            IslandMood.MUTED -> "●  MUTED"
            IslandMood.ERROR -> "●  ATTENTION"
            IslandMood.IDLE -> "●  READY"
        }
        heroState.setTextColor(mood.primary)
        heroTitle.setShadowLayer(dp(12).toFloat(), 0f, 0f, IslandPalette.withAlpha(mood.primary, 130))
        val showWave = mood == IslandMood.LISTENING || mood == IslandMood.SPEAKING
        refreshDiagnostics()
        compactWave.visibility = if (showWave) View.VISIBLE else View.GONE
        capsuleLabel.visibility = if (showWave) View.INVISIBLE else View.VISIBLE
    }

    /** Forwards mic energy to every voice-reactive layer. */
    private fun pushVoiceLevel(rmsdB: Float) {
        if (!::heroOrb.isInitialized) return
        heroOrb.pushVoiceLevel(rmsdB)
        companion.pushVoiceLevel(rmsdB)
        heroWave.pushVoiceLevel(rmsdB)
        pillArt.pushVoiceLevel(rmsdB)
        compactWave.pushVoiceLevel(rmsdB)
        dotView.pushVoiceLevel(rmsdB)
    }

    /** DOT → CAPSULE, without starting listening (callers decide). */
    private fun setCapsule(fromUserSwipe: Boolean = false) {
        if (islandMode == IslandMode.CAPSULE) return
        // The expanded panel only folds when the user swipes it up.
        if (islandMode == IslandMode.EXPANDED && !fromUserSwipe) return
        if (islandMode == IslandMode.EXPANDED) {
            confirmArmed = false
            approvalRow.visibility = View.GONE
        }
        introPending = islandMode == IslandMode.DOT
        islandMode = IslandMode.CAPSULE
        lastIslandActivityMs = SystemClock.uptimeMillis()
        applyModeChrome(animated = true)
    }

    /** Opens the clean expanded agent panel (swipe down / approval needs it). */
    private fun expandIsland() {
        if (islandMode == IslandMode.EXPANDED) return
        val pendingApproval = latestOutcome?.state == CommandState.APPROVAL ||
            latestOutcome?.state == CommandState.QUEUED
        if (listenMode == ListenMode.WAKE) stopListeningInternal()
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
            else -> beginVoiceSession(userTurn = true)
        }
        scheduleIdleCheck()
    }

    /** What the user last said, shown dimmed above Marcus's written answer. */
    private var lastHeard: String? = null

    /** Writes the turn in the expanded panel: your words, then the answer. No other text. */
    private fun showTurn(heard: String?, answer: String?) {
        if (!heard.isNullOrBlank()) lastHeard = heard.trim()
        val you = heard?.trim().orEmpty()
        val reply = answer?.trim().orEmpty()
        val text = when {
            you.isNotEmpty() && reply.isNotEmpty() -> "$you\n$reply"
            reply.isNotEmpty() -> reply
            else -> you
        }
        val span = android.text.SpannableString(text)
        if (you.isNotEmpty()) {
            val dim = if (reply.isNotEmpty()) Color.argb(150, 220, 214, 255) else Color.argb(255, 244, 244, 248)
            span.setSpan(android.text.style.ForegroundColorSpan(dim), 0, you.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (reply.isNotEmpty()) {
                span.setSpan(android.text.style.RelativeSizeSpan(0.82f), 0, you.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(android.text.style.StyleSpan(Typeface.ITALIC), 0, you.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        detailText.text = span
        if (text.isNotEmpty() && detailScroll.visibility != View.VISIBLE) detailScroll.visibility = View.VISIBLE
        fitDetailHeight()
    }

    /** Everything folds back into the resting dot. */
    private fun goDot(userInitiated: Boolean = false) {
        if (islandMode == IslandMode.EXPANDED && !userInitiated) {
            holdExpanded()
            return
        }
        cancelSilenceDot()
        cancelIdleCheck()
        handler.removeCallbacks(speakingFallbackRunnable)
        cancelSilenceFollowUp()
        if (listenMode == ListenMode.ONE_SHOT) stopListeningInternal()
        voiceSessionActive = false
        sessionUnresolved = false
        confirmArmed = false
        userInitiatedSession = false
        wakeResumeAtMs = maxOf(wakeResumeAtMs, SystemClock.uptimeMillis() + WAKE_RESUME_AFTER_SPEECH_MS)
        if (islandMode == IslandMode.DOT) {
            applyModeChrome(animated = false)
            if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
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
            handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
        }
    }

    /**
     * The expanded panel never folds by itself (silence, errors, idle): the turn
     * just ends and the panel stays open until the user swipes it up.
     */
    private fun holdExpanded() {
        cancelSilenceDot()
        cancelIdleCheck()
        cancelSilenceFollowUp()
        if (listenMode == ListenMode.ONE_SHOT) stopListeningInternal()
        voiceSessionActive = false
        sessionUnresolved = false
        if (!MarcusVoiceEngine.isSpeaking() &&
            uiState != DynamicIslandState.THINKING && uiState != DynamicIslandState.EXECUTING
        ) {
            uiState = if (::detailText.isInitialized && detailText.text.isNotBlank()) DynamicIslandState.RESULT
            else DynamicIslandState.WAITING
        }
        updateCapsuleChrome()
        runCatching { syncMoods() }
        refreshDiagnosticsSafe()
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
        syncMoods()
    }

    private fun isMuted(): Boolean = themeConfig.globalMicMuted

    // --------------------------------------------------------------- voice core

    private fun beginVoiceSession(userTurn: Boolean = true) {
        if (busy) return
        userInitiatedSession = userTurn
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
        ensureMicForeground()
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
        // Every caller (start of listening, mouth opens, sound energy, partial
        // text) is proof of activity, so the silence window restarts from here.
        lastVoiceActivityMs = SystemClock.uptimeMillis()
        if (islandMode != IslandMode.DOT && listenMode == ListenMode.ONE_SHOT) {
            handler.postDelayed(silenceDotRunnable, SILENCE_TO_DOT_MS)
        }
    }

    /** Set once the on-device engine proved unusable here; wake then uses the cloud engine. */
    private var onDeviceWakeBroken = false
    private var currentWakeOnDevice = false
    /** Wake sessions on the on-device engine that ended without hearing any words. */
    private var silentOnDeviceSessions = 0
    /** Loudest mic level of the current recogniser session (to tell "nobody spoke" from "engine deaf"). */
    private var sessionPeakRms = 0f

    private fun startWakeRecognizer() {
        if (!wakeSessionActive || isMuted()) return
        // Silent path first: detect the name locally instead of opening a
        // recognizer session (which is what beeps).
        if (startSherpaWake() == true) return
        ensureMicForeground()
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
        createRecognizer(wakeMode = true)
    }

    /**
     * Tries the offline keyword spotter. Returns true when it owns the
     * microphone, null when the model is missing so the caller falls back.
     */
    private fun startSherpaWake(): Boolean? {
        if (commandSessionActive()) return true
        val engine = sherpaWake ?: SherpaWakeEngine(this) { keyword ->
            if (!wakeSessionActive || isMuted() || busy) return@SherpaWakeEngine
            if (commandSessionActive()) return@SherpaWakeEngine
            MarcusLogStore.append("Island: wake engine sherpa hit - $keyword")
            // Release the microphone so the command session can take it over.
            stopSherpaWake()
            handleWakeTranscript("Hey Marcus")
        }.also { sherpaWake = it }
        if (!engine.isAvailable()) return null
        if (!engine.start()) return null
        wakeRecognizerReady = true
        lastRecognizerError = 0
        MarcusLogStore.append("Island: wake engine sherpa (silent)")
        refreshDiagnosticsSafe()
        return true
    }

    private fun commandSessionActive(): Boolean =
        listenMode == ListenMode.ONE_SHOT || listenMode == ListenMode.WAKE

    private fun stopSherpaWake() {
        sherpaWake?.stop()
        sherpaWake = null
    }

    private fun createRecognizer(wakeMode: Boolean) {
        val generation = ++recognizerGeneration
        try {
            // The beep comes from the Google app's cloud recogniser, not from us.
            // The on-device recogniser (Android 12+) runs inside the platform and
            // stays silent, which is what makes Assistant-style wake listening
            // possible at all. Fall back to the cloud one only when missing.
            val onDevice = wakeMode && !onDeviceWakeBroken && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(this) }.getOrDefault(false)
            currentWakeOnDevice = onDevice
            sessionPeakRms = 0f
            if (wakeMode) {
                MarcusLogStore.append(
                    "Island: wake engine ${if (onDevice) "on-device (silent)" else "cloud (system beep possible)"}"
                )
                // Cloud engine only: hush the beep streams it uses.
                if (!onDevice) hushSonification()
            }
            val engine = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
                else SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = engine.apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        // Start cue ab tak mute window ke andar baj chuka hoga.
                        WakeCueMute.unmuteSoon()
                        wakeFailureCount = 0
                        if (listenMode == ListenMode.WAKE) wakeRecognizerReady = true
                        lastRecognizerError = 0
                        refreshDiagnosticsSafe()
                    }

                    override fun onBeginningOfSpeech() {
                        wakeTurnOpen = false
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
                        if (rmsdB > sessionPeakRms) sessionPeakRms = rmsdB
                        if (rmsdB > 1f) scheduleSilenceDot()
                        pushVoiceLevel(rmsdB)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        // Stop cue ke liye dobara mute — results aate hi unmute ho jayega.
                        WakeCueMute.mute(this@FloatingChatHeadService)
                        cancelSilenceDot()
                        if (listenMode == ListenMode.ONE_SHOT) {
                            setUiState(DynamicIslandState.THINKING)
                        }
                    }

                    override fun onError(error: Int) {
                        if (generation == recognizerGeneration) WakeCueMute.unmuteSoon()
                        val wasWake = listenMode == ListenMode.WAKE
                        val wasOneShot = listenMode == ListenMode.ONE_SHOT
                        val onDot = islandMode == IslandMode.DOT
                        stopListeningInternal()
                        cancelSilenceDot()
                        MarcusLogStore.append("Island recognizer error $error (wake=$wasWake, oneShot=$wasOneShot)")
                        // The silent on-device engine often lacks the language pack
                        // (12/13), or fails outright on some phones (3/5/9/11). Then
                        // "Hey Marcus" can never be heard: switch to the cloud engine
                        // for good instead of retrying a dead engine forever.
                        if (wasWake && currentWakeOnDevice && error != SpeechRecognizer.ERROR_NO_MATCH &&
                            error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && error != SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                        ) {
                            onDeviceWakeBroken = true
                            wakeFailureCount = 0
                            MarcusLogStore.append("Island: on-device wake engine failed ($error) — switching to cloud engine")
                        }
                        lastRecognizerError = error
                        lastRecognizerErrorMs = SystemClock.uptimeMillis()
                        refreshDiagnosticsSafe()
                        if (wasOneShot && wakeTurnOpen && !onDot) {
                            // Wake word, then silence: greet instead of vanishing.
                            greetSilentWake()
                        } else if (wasOneShot && !onDot) {
                            // Nothing usable was said → fold back to the dot.
                            goDot()
                        } else if (wasOneShot) {
                            if (wakeSessionActive && !isMuted()) handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
                        }
                        if (wasWake && wakeSessionActive && !isMuted() && islandMode == IslandMode.DOT) {
                            handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        // A newer recogniser owns the microphone now: this one is stale.
                        if (generation != recognizerGeneration) return
                        WakeCueMute.unmuteSoon()
                        val spoken = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        val mode = listenMode
                        stopListeningInternal()
                        cancelSilenceDot()
                        cancelSilenceFollowUp()
                        if (mode == ListenMode.WAKE && currentWakeOnDevice) {
                            if (spoken.isEmpty()) {
                                // Only count sessions where someone clearly spoke.
                                if (sessionPeakRms > 5f && ++silentOnDeviceSessions >= 3) {
                                    onDeviceWakeBroken = true
                                    MarcusLogStore.append("Island: on-device wake engine hears nothing — switching to cloud engine")
                                }
                            } else silentOnDeviceSessions = 0
                        }
                        if (spoken.isEmpty()) {
                            if (mode == ListenMode.ONE_SHOT && wakeTurnOpen) {
                                greetSilentWake()
                                return
                            }
                            if (mode == ListenMode.WAKE && wakeSessionActive) {
                                handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
                            } else if (islandMode != IslandMode.DOT) {
                                goDot()
                            }
                            return
                        }
                        if (mode == ListenMode.WAKE) {
                            if (IntentRouter.containsWakePhrase(spoken)) {
                                handleWakeTranscript(spoken)
                            } else if (wakeSessionActive) {
                                handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
                            }
                        } else {
                            submitCommand(spoken, "Voice")
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (generation != recognizerGeneration) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                            .trim()
                        if (text.isBlank()) return
                        wakeTurnOpen = false
                        scheduleSilenceDot()
                        lastIslandActivityMs = SystemClock.uptimeMillis()
                        if (listenMode == ListenMode.ONE_SHOT) {
                            // Live transcript in the expanded agent panel.
                            if (islandMode == IslandMode.EXPANDED) {
                                showTurn(text, null)
                                if (detailScroll.visibility != View.VISIBLE) detailScroll.visibility = View.VISIBLE
                                fitDetailHeight()
                            }
                            return
                        }
                        // Wake mode: act the moment the phrase shows up. Waiting for
                        // the final result is what made "Hey Marcus" feel dead — the
                        // session often ended first, and all the phone did was beep.
                        // The phrase only opens the nudge; Marcus never speaks here.
                        if (listenMode == ListenMode.WAKE && IntentRouter.containsWakePhrase(text)) {
                            handleWakeTranscript(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, OperatorProfileStore(applicationContext).profile.language)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    if (wakeMode) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    // One session = one system beep. A wake session therefore stays
                    // open far longer, while a command session keeps its quick 1.8s
                    // end-of-speech so the answer is not delayed.
                    putExtra(
                        "android.speech.extra.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS",
                        if (wakeMode) WAKE_INPUT_SILENCE_MS else 1800L
                    )
                    putExtra(
                        "android.speech.extra.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS",
                        if (wakeMode) WAKE_INPUT_SILENCE_MS else 3000L
                    )
                }
                // Cue beep ko dabane ke liye: session start se pehle streams mute,
                // onReadyForSpeech par wapas. (apply-block ke andar `this` recognizer
                // hai, isliye service ka explicit naam.)
                WakeCueMute.mute(this@FloatingChatHeadService)
                startListening(intent)
            }
        } catch (e: Exception) {
            MarcusLogStore.append("Voice recognizer could not start: ${e.message}")
            WakeCueMute.unmute()
            stopListeningInternal()
            voiceSessionActive = false
            goDot()
        }
    }

    /**
     * A wake phrase was heard. It only reflects what the microphone picked up:
     * it must never make Marcus speak on its own. A phrase-only hit ("Hey
     * Marcus" with no command) opens nothing and stays completely silent, so
     * accidental matches on ambient noise are harmless. Only a real command
     * after the phrase ("Hey Marcus, call mom") acts.
     */
    private fun handleWakeTranscript(transcript: String) {
        // The wake recognizer restarts right after a hit; ignore a duplicate
        // detection of the same utterance so the capsule doesn't double-fire.
        val now = SystemClock.uptimeMillis()
        if (now - lastWakeHandledMs < WAKE_DEBOUNCE_MS) {
            MarcusLogStore.append("Island: duplicate wake ignored")
            return
        }
        lastWakeHandledMs = now
        MarcusLogStore.append("Island: wake heard \"${transcript.take(40)}\"")
        val after = IntentRouter.afterWakePhrase(transcript)
        if (after.isBlank()) {
            // Phrase only ("Hey Marcus"): open the nudge and start listening —
            // this is the whole point of the wake word. It still never speaks
            // by itself; Marcus waits silently for a real command. A wake hit is
            // not a tap, so proactive follow-ups stay disarmed.
            MarcusLogStore.append("Island: wake phrase heard — opening the nudge")
            wakeTurnOpen = true
            wakeResumeAtMs = now + WAKE_RESUME_AFTER_SPEECH_MS
            beginVoiceSession(userTurn = false)
            return
        }
        cancelSilenceDot()
        cancelSilenceFollowUp()
        voiceSessionActive = true
        userInitiatedSession = true
        followUpSpokenThisSession = false
        sessionUnresolved = true
        if (islandMode == IslandMode.DOT) setCapsule()
        setUiState(DynamicIslandState.WAKE_DETECTED)
        submitCommand(after, "Wake")
    }

    private fun stopListeningInternal() {
        stopSherpaWake()
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        listenMode = ListenMode.NONE
        wakeRecognizerReady = false
        refreshDiagnosticsSafe()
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
            // Wake listening pauses while TTS talks; it never hears itself.
            if (listenMode == ListenMode.WAKE) stopListeningInternal()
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
        wakeResumeAtMs = SystemClock.uptimeMillis() + WAKE_RESUME_AFTER_SPEECH_MS
        if (islandMode == IslandMode.DOT) {
            updateCapsuleChrome()
            if (wakeSessionActive && listenMode == ListenMode.NONE && !isMuted()) {
                handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
            }
            return
        }
        updateCapsuleChrome()
        lastIslandActivityMs = SystemClock.uptimeMillis()
        when (islandMode) {
            IslandMode.CAPSULE -> {
                if (voiceSessionActive && userInitiatedSession && !busy && !isMuted() &&
                    hasMicPermission() && SpeechRecognizer.isRecognitionAvailable(this)
                ) {
                    startOneShotRecognizer()
                } else {
                    if (wakeSessionActive) {
                        wakeResumeAtMs = maxOf(wakeResumeAtMs, SystemClock.uptimeMillis() + WAKE_RESUME_AFTER_SPEECH_MS)
                        handler.postDelayed(wakeRestartRunnable, WAKE_RESTART_MS)
                    }
                    scheduleIdleCheck()
                }
            }
            IslandMode.EXPANDED -> {
                if (voiceSessionActive && userInitiatedSession && !busy && !isMuted() &&
                    hasMicPermission() && SpeechRecognizer.isRecognitionAvailable(this) &&
                    latestOutcome?.state != CommandState.APPROVAL &&
                    latestOutcome?.state != CommandState.QUEUED
                ) {
                    startOneShotRecognizer()
                } else {
                    scheduleIdleCheck()
                }
            }
            IslandMode.DOT -> Unit // handled above (early return)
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
            sessionActive = voiceSessionActive && userInitiatedSession && islandMode != IslandMode.DOT,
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

    /**
     * The cloud recogniser beeps through the system/notification sonification
     * streams. Only when we are forced onto it, hush exactly those two for a
     * moment around the session start; media, calls and alarms are never
     * touched, and a stream that the user already muted stays muted.
     */
    private fun hushSonification(ms: Long = 700L) {
        val audio = runCatching { getSystemService(AudioManager::class.java) }.getOrNull() ?: return
        val streams = intArrayOf(AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION)
        val wereMuted = BooleanArray(streams.size) { index ->
            runCatching { audio.isStreamMute(streams[index]) }.getOrDefault(false)
        }
        streams.indices.forEach { index ->
            if (!wereMuted[index]) runCatching { audio.adjustStreamVolume(streams[index], AudioManager.ADJUST_MUTE, 0) }
        }
        handler.postDelayed({
            streams.indices.forEach { index ->
                if (!wereMuted[index]) runCatching { audio.adjustStreamVolume(streams[index], AudioManager.ADJUST_UNMUTE, 0) }
            }
        }, ms)
    }

    /** "Marcus" … silence: one short greeting, then back to the resting dot. */
    private fun greetSilentWake() {
        if (!wakeTurnOpen) return
        wakeTurnOpen = false
        val line = MarcusPersonaEngine.wakeGreeting(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
        MarcusLogStore.append("Island: wake turn empty — greeting")
        // Greeting TTS mute window mein na jaaye — turant awaaz wapas.
        WakeCueMute.unmute()
        if (islandMode == IslandMode.EXPANDED) {
            detailText.text = line
            detailScroll.visibility = View.VISIBLE
            fitDetailHeight()
        }
        runCatching {
            MarcusVoiceEngine.speak(
                applicationContext, line,
                OperatorProfileStore(applicationContext).profile.language
            )
        }
        goDot()
    }

    // ------------------------------------------------------------ command flow

    private fun submitCommand(command: String, source: String) {
        if (busy) return
        wakeTurnOpen = false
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
            showTurn(command, null)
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
        showTurn(lastHeard.takeIf { !approvedPending }, outcome.message)
        if (resolved && ::companion.isInitialized) runCatching { companion.cheer() }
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
            if (islandMode == IslandMode.CAPSULE && voiceSessionActive && userInitiatedSession &&
                !isMuted() && hasMicPermission() && SpeechRecognizer.isRecognitionAvailable(this)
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
            .setContentText("Say \"Hey Marcus\" or tap the dot · tap the island to expand.")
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
        WakeCueMute.unmute()
        morphAnimator?.cancel()
        MarcusVoiceEngine.setSpeakingListener(null)
        if (::auraOrb.isInitialized) auraOrb.stopAura()
        if (::auraRim.isInitialized) auraRim.stopAura()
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
     * Compact control on the right edge of the nudge: a mic that toggles the
     * global microphone mute, which swaps to a rounded stop square while Marcus
     * is speaking (tap = silence). Drawn as a domed glass button with a key-light
     * gloss; while active a soft halo breathes around it.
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

        /** True while actively listening/speaking → accent colour + halo. */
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
        private val green = IslandPalette.EMERALD
        private val cyan = IslandPalette.CYAN
        private val red = IslandPalette.RED
        private var domeShader: RadialGradient? = null
        private var domeKey = 0
        private var shown = false

        override fun onVisibilityAggregated(isVisible: Boolean) {
            super.onVisibilityAggregated(isVisible)
            shown = isVisible
            if (isVisible) invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            val outer = minOf(w, h) / 2f
            val r = outer * 0.84f
            val t = SystemClock.uptimeMillis() / 1000f

            val tint = when {
                icon == Icon.STOP -> Color.rgb(250, 250, 252)
                icon == Icon.MIC_MUTED -> red
                active -> cyan
                else -> Color.WHITE
            }
            // Breathing halo while live.
            if (active || icon == Icon.STOP) {
                val breathe = 0.5f + 0.5f * sin(t * 4.2f)
                stroke.shader = null
                stroke.strokeWidth = 1.4f * density
                stroke.color = IslandPalette.withAlpha(if (icon == Icon.STOP) green else cyan, (70 + 110 * breathe).roundToInt())
                canvas.drawCircle(cx, cy, r + (outer - r) * (0.4f + 0.5f * breathe), stroke)
            }

            // Domed glass chip.
            val key = tint xor (w.toInt() shl 8)
            if (domeShader == null || domeKey != key) {
                domeKey = key
                domeShader = RadialGradient(
                    cx - r * 0.3f, cy - r * 0.45f, r * 1.6f,
                    intArrayOf(
                        IslandPalette.withAlpha(tint, if (icon == Icon.MIC && !active) 46 else 70),
                        IslandPalette.withAlpha(tint, 16),
                        Color.argb(40, 0, 0, 0)
                    ),
                    floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
                )
            }
            fill.shader = domeShader
            canvas.drawCircle(cx, cy, r, fill)
            fill.shader = null
            stroke.strokeWidth = 0.8f * density
            stroke.color = Color.argb(60, 255, 255, 255)
            canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 200f, 140f, false, stroke)

            when (icon) {
                Icon.STOP -> {
                    val side = r * 0.62f
                    fill.color = Color.rgb(250, 250, 252)
                    canvas.drawRoundRect(
                        cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f,
                        side * 0.28f, side * 0.28f, fill
                    )
                }
                Icon.MIC, Icon.MIC_MUTED -> {
                    val color = when (icon) {
                        Icon.MIC_MUTED -> Color.rgb(170, 170, 180)
                        else -> if (active) Color.rgb(220, 252, 255) else Color.rgb(240, 240, 244)
                    }
                    val bodyW = r * 0.4f
                    val bodyTop = cy - r * 0.56f
                    val bodyBottom = cy + r * 0.04f
                    fill.color = color
                    canvas.drawRoundRect(
                        cx - bodyW / 2f, bodyTop, cx + bodyW / 2f, bodyBottom,
                        bodyW / 2f, bodyW / 2f, fill
                    )
                    stroke.color = color
                    stroke.strokeWidth = 1.6f * density
                    canvas.drawArc(
                        cx - r * 0.42f, cy - r * 0.22f, cx + r * 0.42f, cy + r * 0.44f,
                        0f, 180f, false, stroke
                    )
                    canvas.drawLine(cx, cy + r * 0.44f, cx, cy + r * 0.62f, stroke)
                    if (icon == Icon.MIC_MUTED) {
                        stroke.color = red
                        stroke.strokeWidth = 1.9f * density
                        canvas.drawLine(cx - r * 0.5f, cy - r * 0.5f, cx + r * 0.5f, cy + r * 0.5f, stroke)
                    }
                }
            }
            if (shown && (active || icon == Icon.STOP)) postInvalidateOnAnimation()
        }
    }

    /**
     * Aura layers of the island, drawn in two instances:
     *
     *  - **back** (`front = false`, behind the translucent glass, expanded only):
     *    two slowly drifting nebula clouds in the mood colours plus a soft top
     *    key-light — the cinematic "space" the Marcus core floats in.
     *  - **front** (`front = true`, above the glass, compact + expanded): a
     *    rotating light-sweep rim (conic gradient) with a wide soft glow pass,
     *    and the one-shot burst ring when the panel opens.
     *
     * Canvas-only, cached shaders moved with local matrices; pauses itself when
     * hidden or detached — it never animates in the background.
     */
    private class AuraOrbView(context: Context, private val front: Boolean) : View(context) {

        /** Current corner radius (dp), follows the morph so the rim hugs the glass. */
        var cornerDp: Float = EXPANDED_RADIUS_DP
            set(value) {
                field = value
                invalidate()
            }

        /** Subtler rim for the compact nudge. */
        var compact: Boolean = false

        /** 1f right after expanding; decays to 0 and drives the burst ring. */
        var burst: Float = 0f

        var mood: IslandMood = IslandMood.IDLE
            set(value) {
                if (field == value) return
                field = value
                fromPrimary = primary
                fromSecondary = secondary
                blendStartMs = SystemClock.uptimeMillis()
                invalidate()
            }

        private var running = false
        private val density = resources.displayMetrics.density
        private var primary = IslandMood.IDLE.primary
        private var secondary = IslandMood.IDLE.secondary
        private var fromPrimary = primary
        private var fromSecondary = secondary
        private var blendStartMs = 0L

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()
        private val clip = Path()
        private val matrix = Matrix()
        private var nebulaA: RadialGradient? = null
        private var nebulaB: RadialGradient? = null
        private var rimShader: SweepGradient? = null
        private var keyLight: LinearGradient? = null
        private var keyLightH = 0
        private var cachedP = 0
        private var cachedS = 0

        fun startAura() {
            running = true
            invalidate()
        }

        fun stopAura() {
            running = false
        }

        override fun onDetachedFromWindow() {
            running = false
            super.onDetachedFromWindow()
        }

        private fun updateColors() {
            val p = ((SystemClock.uptimeMillis() - blendStartMs) / 420f).coerceIn(0f, 1f)
            val e = p * p * (3f - 2f * p)
            primary = IslandPalette.lerp(fromPrimary, mood.primary, e)
            secondary = IslandPalette.lerp(fromSecondary, mood.secondary, e)
            if (primary == cachedP && secondary == cachedS && rimShader != null) return
            cachedP = primary
            cachedS = secondary
            val a = IslandPalette::withAlpha
            nebulaA = RadialGradient(0f, 0f, 1f, intArrayOf(a(primary, 120), a(primary, 36), a(primary, 0)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            nebulaB = RadialGradient(0f, 0f, 1f, intArrayOf(a(secondary, 110), a(secondary, 30), a(secondary, 0)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            rimShader = SweepGradient(
                0f, 0f,
                intArrayOf(
                    a(primary, 0), a(primary, 40), a(IslandPalette.lerp(primary, Color.WHITE, 0.55f), 255),
                    a(primary, 60), a(secondary, 0), a(secondary, 150), a(primary, 0)
                ),
                floatArrayOf(0f, 0.12f, 0.2f, 0.3f, 0.5f, 0.72f, 1f)
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            updateColors()
            val t = SystemClock.uptimeMillis() / 1000f
            val radius = (cornerDp * density).coerceAtMost(minOf(w, h) / 2f)
            val energy = when (mood) {
                IslandMood.LISTENING -> 0.85f + 0.15f * sin(t * 5f)
                IslandMood.SPEAKING -> 0.9f + 0.1f * sin(t * 6f)
                IslandMood.THINKING -> 0.8f
                IslandMood.ERROR -> 0.75f
                IslandMood.MUTED -> 0.35f
                IslandMood.IDLE -> 0.55f + 0.1f * sin(t * 1.8f)
            }

            if (!front) {
                rect.set(0f, 0f, w, h)
                clip.reset()
                clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(clip)
                // Nebula A drifts around the upper-left, B around the lower-right.
                val ra = w * 0.62f
                val ax = w * (0.3f + 0.14f * sin(t * 0.23f))
                val ay = h * (0.22f + 0.1f * cos(t * 0.31f))
                matrix.reset()
                matrix.setScale(ra, ra * 0.8f)
                matrix.postTranslate(ax, ay)
                nebulaA?.setLocalMatrix(matrix)
                fillPaint.shader = nebulaA
                fillPaint.alpha = (255 * energy).roundToInt().coerceIn(0, 255)
                canvas.drawRect(rect, fillPaint)
                val rb = w * 0.56f
                val bx = w * (0.74f + 0.12f * cos(t * 0.19f))
                val by = h * (0.62f + 0.14f * sin(t * 0.27f))
                matrix.reset()
                matrix.setScale(rb, rb * 0.9f)
                matrix.postTranslate(bx, by)
                nebulaB?.setLocalMatrix(matrix)
                fillPaint.shader = nebulaB
                fillPaint.alpha = (220 * energy).roundToInt().coerceIn(0, 255)
                canvas.drawRect(rect, fillPaint)
                // Top key-light (studio spotlight).
                if (keyLight == null || keyLightH != h.toInt()) {
                    keyLightH = h.toInt()
                    keyLight = LinearGradient(0f, 0f, 0f, h * 0.45f,
                        Color.argb(26, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
                }
                fillPaint.shader = keyLight
                fillPaint.alpha = 255
                canvas.drawRect(rect, fillPaint)
                fillPaint.shader = null
                canvas.restore()
            } else {
                val speed = when (mood) {
                    IslandMood.THINKING -> 210f
                    IslandMood.LISTENING, IslandMood.SPEAKING -> 150f
                    IslandMood.MUTED -> 30f
                    else -> 70f
                }
                matrix.reset()
                matrix.setRotate((t * speed) % 360f)
                matrix.postTranslate(w / 2f, h / 2f)
                rimShader?.setLocalMatrix(matrix)
                strokePaint.shader = rimShader
                val rimEnergy = if (compact) energy * 0.75f else energy
                // Wide soft glow pass, then the crisp rim.
                val glowW = (if (compact) 3f else 5f) * density
                strokePaint.strokeWidth = glowW
                strokePaint.alpha = (90 * rimEnergy).roundToInt().coerceIn(0, 255)
                rect.set(glowW / 2f, glowW / 2f, w - glowW / 2f, h - glowW / 2f)
                canvas.drawRoundRect(rect, radius - glowW / 2f, radius - glowW / 2f, strokePaint)
                val rimW = (if (compact) 1.1f else 1.4f) * density
                strokePaint.strokeWidth = rimW
                strokePaint.alpha = (255 * rimEnergy).roundToInt().coerceIn(0, 255)
                rect.set(rimW / 2f, rimW / 2f, w - rimW / 2f, h - rimW / 2f)
                canvas.drawRoundRect(rect, radius - rimW / 2f, radius - rimW / 2f, strokePaint)
                strokePaint.shader = null
                strokePaint.alpha = 255

                // One-shot burst ring right after the panel opens.
                if (burst > 0.01f) {
                    burst = (burst - 0.02f).coerceAtLeast(0f)
                    val grow = (1f - burst) * 6f * density
                    val inset = (1f * density + grow)
                    rect.set(inset, inset, w - inset, h - inset)
                    strokePaint.strokeWidth = (2.6f * burst + 0.4f) * density
                    strokePaint.color = IslandPalette.withAlpha(IslandPalette.lerp(primary, Color.WHITE, 0.4f), (200 * burst).roundToInt())
                    canvas.drawRoundRect(rect, (radius - grow).coerceAtLeast(0f), (radius - grow).coerceAtLeast(0f), strokePaint)
                }
            }
            if (running && visibility == View.VISIBLE) postInvalidateOnAnimation()
        }
    }
}
