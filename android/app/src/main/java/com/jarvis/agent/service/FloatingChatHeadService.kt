package com.jarvis.agent.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import java.util.WeakHashMap
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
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
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private data class OverlayPalette(
    val carbon: Int,
    val graphite: Int,
    val recessed: Int,
    val champagne: Int,
    val champagneDim: Int,
    val softBrass: Int,
    val ivory: Int,
    val ash: Int,
    val muted: Int,
    val sage: Int,
    val amber: Int,
    val oxide: Int,
    val hairline: Int
)

private val DARK_OVERLAY = OverlayPalette(
    carbon = 0xFF09090B.toInt(),
    graphite = 0xFF101115.toInt(),
    recessed = 0xFF0B0C0F.toInt(),
    champagne = 0xFFC9A86A.toInt(),
    champagneDim = 0xFF8A7147.toInt(),
    softBrass = 0xFFE5D3B3.toInt(),
    ivory = 0xFFF3EFE6.toInt(),
    ash = 0xFF948F86.toInt(),
    muted = 0xFF858079.toInt(),
    sage = 0xFF5B9A7E.toInt(),
    amber = 0xFFD4884A.toInt(),
    oxide = 0xFFD97567.toInt(),
    hairline = 0xFF29262A.toInt()
)

private val LIGHT_OVERLAY = OverlayPalette(
    carbon = 0xFFF7F7F5.toInt(),
    graphite = 0xFFFFFFFF.toInt(),
    recessed = 0xFFF0F0ED.toInt(),
    champagne = 0xFF805B18.toInt(),
    champagneDim = 0xFFB49A67.toInt(),
    softBrass = 0xFF705214.toInt(),
    ivory = 0xFF202124.toInt(),
    ash = 0xFF62666D.toInt(),
    muted = 0xFF68676B.toInt(),
    sage = 0xFF27745A.toInt(),
    amber = 0xFF9A5B16.toInt(),
    oxide = 0xFFB3261E.toInt(),
    hairline = 0xFFD9DAD6.toInt()
)

/** User-initiated, cutout-aware circular Marcus nudge with voice and live task receipts. */
class FloatingChatHeadService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var bubbleContainer: FrameLayout
    private lateinit var bubbleParams: WindowManager.LayoutParams
    private lateinit var nudgeView: LinearLayout
    private lateinit var nudgeParams: WindowManager.LayoutParams
    private lateinit var pillState: TextView
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var taskText: TextView
    private lateinit var responseText: TextView
    private lateinit var inputText: EditText
    private lateinit var confirmationPanel: LinearLayout
    private lateinit var confirmationText: TextView
    private lateinit var confirmAction: TextView

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commandProcessor by lazy { MarcusCommandProcessor(applicationContext) }
    private var speechRecognizer: SpeechRecognizer? = null
    private var overlayOpen = false
    private var dragging = false
    private var bubbleMoved = false
    private var cutoutCenterX: Int? = null
    private var cutoutCenterY: Int? = null
    private var busy = false
    private var startX = 0f
    private var startY = 0f
    private var initialX = 0
    private var initialY = 0
    private var safeLeft = 0
    private var safeTop = 0
    private var safeRight = 0
    private var safeBottom = 0
    private var latestEntryId: String? = null
    private var latestOutcome: CommandOutcome? = null
    private var pendingAction: Boolean? = null
    private var colors = DARK_OVERLAY
    private var overlayDark = true
    private var themeMode = MarcusThemeMode.SYSTEM
    private lateinit var themeConfig: MarcusConfig
    private val backgroundColors = WeakHashMap<GradientDrawable, Pair<Int, Int?>>()

    companion object {
        private const val CHANNEL_ID = "jarvis_floating_pill_channel"
        private const val NOTIFICATION_ID = 142
        private const val ACTION_STOP = "com.jarvis.agent.STOP_FLOATING_PILL"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) {
                MarcusLogStore.append("Floating pill not started: overlay permission is missing")
                return false
            }
            return try {
                val intent = Intent(context, FloatingChatHeadService::class.java)
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                MarcusLogStore.append("Floating pill start rejected: ${e.message}")
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingChatHeadService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        MarcusVoiceEngine.init(applicationContext)
        themeConfig = MarcusConfig(applicationContext)
        themeMode = themeConfig.themeMode
        overlayDark = resolveOverlayDark(themeMode)
        colors = if (overlayDark) DARK_OVERLAY else LIGHT_OVERLAY
        try {
            createBubble()
            createNudge()
            observeExecution()
            observeTheme()
            _running.value = true
        } catch (e: Exception) {
            MarcusLogStore.append("Floating pill view failed: ${e.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::themeConfig.isInitialized) {
            applyOverlayTheme(resolveOverlayDark(themeMode, newConfig))
        }
    }

    private fun resolveOverlayDark(
        mode: MarcusThemeMode,
        configuration: Configuration = resources.configuration
    ): Boolean = when (mode) {
        MarcusThemeMode.SYSTEM -> {
            configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        MarcusThemeMode.LIGHT -> false
        MarcusThemeMode.DARK -> true
    }

    private fun observeTheme() {
        scope.launch {
            themeConfig.themeModeFlow.collect { mode ->
                themeMode = mode
                applyOverlayTheme(resolveOverlayDark(mode))
            }
        }
    }

    private fun applyOverlayTheme(dark: Boolean) {
        if (dark == overlayDark) return
        val source = colors
        val target = if (dark) DARK_OVERLAY else LIGHT_OVERLAY
        val mapping = mapOf(
            source.carbon to target.carbon,
            source.graphite to target.graphite,
            source.recessed to target.recessed,
            source.champagne to target.champagne,
            source.champagneDim to target.champagneDim,
            source.softBrass to target.softBrass,
            source.ivory to target.ivory,
            source.ash to target.ash,
            source.muted to target.muted,
            source.sage to target.sage,
            source.amber to target.amber,
            source.oxide to target.oxide,
            source.hairline to target.hairline
        )
        colors = target
        overlayDark = dark
        if (::bubbleContainer.isInitialized) recolorView(bubbleContainer, mapping)
        if (::nudgeView.isInitialized) recolorView(nudgeView, mapping)
        if (::statusText.isInitialized) updateLatestReceipt()
    }

    private fun recolorView(view: View, mapping: Map<Int, Int>) {
        fun mapped(color: Int): Int = mapping[color] ?: color
        if (view is TextView) {
            view.setTextColor(mapped(view.currentTextColor))
            if (view is EditText) view.setHintTextColor(mapped(view.currentHintTextColor))
        }
        val gradient = view.background as? GradientDrawable
        val tracked = gradient?.let { backgroundColors[it] }
        if (gradient != null && tracked != null) {
            val (fill, stroke) = tracked
            val nextFill = mapped(fill)
            val nextStroke = stroke?.let { mapped(it) }
            gradient.setColor(nextFill)
            if (nextStroke != null) gradient.setStroke(dp(1), nextStroke)
            backgroundColors[gradient] = nextFill to nextStroke
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) recolorView(view.getChildAt(index), mapping)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble() {
        val containerSize = dp(44)
        val discSize = dp(32)
        bubbleContainer = FrameLayout(this).apply {
            contentDescription = "Tap to expand Marcus and talk; drag to move"
            isClickable = true
        }
        val disc = FrameLayout(this).apply {
            background = drawable(colors.recessed, discSize / 2f, colors.champagneDim)
            elevation = dp(4).toFloat()
        }
        disc.addView(TextView(this).apply {
            text = "M"
            setTextColor(colors.softBrass)
            textSize = 16f
            typeface = font(R.font.instrument_serif)
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        statusDot = View(this).apply {
            background = drawable(colors.sage, dp(5) / 2f)
        }
        disc.addView(statusDot, FrameLayout.LayoutParams(dp(5), dp(5)).apply {
            gravity = Gravity.END or Gravity.BOTTOM
            rightMargin = dp(3)
            bottomMargin = dp(3)
        })
        bubbleContainer.addView(disc, FrameLayout.LayoutParams(discSize, discSize).apply {
            gravity = Gravity.CENTER
        })
        // Kept for receipt state updates; the collapsed design exposes only the disc and dot.
        pillState = TextView(this).apply {
            text = "ON DEVICE"
            visibility = View.GONE
        }

        bubbleParams = WindowManager.LayoutParams(
            containerSize,
            containerSize,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (displayWidth() - containerSize) / 2
            y = 0
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        bubbleContainer.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    startX = event.rawX
                    startY = event.rawY
                    initialX = bubbleParams.x
                    initialY = bubbleParams.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) dragging = true
                    if (dragging) {
                        bubbleMoved = true
                        bubbleParams.x = initialX + dx.toInt()
                        bubbleParams.y = initialY + dy.toInt()
                        constrainBubble()
                        runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        expandNudge()
                        if (overlayOpen) startListening()
                    } else {
                        constrainBubble()
                        runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; true }
                else -> false
            }
        }
        windowManager.addView(bubbleContainer, bubbleParams)
        positionBubbleAtCutout()
        observeInsets(bubbleContainer, false)
    }

    private fun createNudge() {
        nudgeView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = drawable(colors.graphite, dp(18).toFloat(), colors.hairline)
            elevation = dp(8).toFloat()
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        nudgeView.addView(TextView(this).apply {
            text = "Marcus"
            setTextColor(colors.softBrass)
            textSize = 18f
            typeface = font(R.font.instrument_serif)
        }, matchWidth())
        nudgeView.addView(TextView(this).apply {
            text = "Tap to talk · session receipts"
            setTextColor(colors.muted)
            textSize = 8f
            typeface = font(R.font.ibm_plex_mono)
            setPadding(0, dp(3), 0, dp(10))
        }, matchWidth())
        taskText = textView("No task in this session", colors.ivory, 13f, R.font.geist, 3)
        nudgeView.addView(taskText, matchWidth().apply { bottomMargin = dp(8) })
        statusText = textView("Voice, text and approval controls", colors.ash, 10f, R.font.ibm_plex_mono, 2)
        nudgeView.addView(statusText, matchWidth().apply { bottomMargin = dp(6) })
        responseText = textView("Only returned states and artifacts appear here.", colors.ash, 12f, R.font.geist, 6)
        nudgeView.addView(responseText, matchWidth().apply { bottomMargin = dp(12) })

        val voice = actionButton("Voice")
        voice.setOnClickListener { startListening() }
        val approval = actionButton("Approval")
        approval.setOnClickListener {
            val outcome = latestOutcome
            if (outcome?.state == CommandState.APPROVAL && outcome.commandId.isNotBlank()) {
                showConfirmation(true)
            } else {
                statusText.text = "No approval is waiting in this app session."
                statusText.setTextColor(colors.ash)
            }
        }
        nudgeView.addView(buttonRow(voice, approval), matchWidth().apply { bottomMargin = dp(8) })

        inputText = EditText(this).apply {
            hint = "Type a request…"
            setHintTextColor(colors.muted)
            setTextColor(colors.ivory)
            setTextSize(13f)
            typeface = font(R.font.geist)
            background = drawable(colors.recessed, dp(12).toFloat(), colors.hairline)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            maxLines = 2
            isSingleLine = false
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    submitInput("Text")
                    true
                } else false
            }
        }
        nudgeView.addView(inputText, matchWidth().apply { bottomMargin = dp(8) })
        val send = actionButton("Send", primary = true)
        send.setOnClickListener { submitInput("Text") }
        val console = actionButton("Open Marcus")
        console.setOnClickListener { openConsole() }
        nudgeView.addView(buttonRow(send, console), matchWidth().apply { bottomMargin = dp(8) })

        val cancel = actionButton("Cancel queued")
        cancel.setOnClickListener {
            val outcome = latestOutcome
            if ((outcome?.state == CommandState.APPROVAL || outcome?.state == CommandState.QUEUED) && outcome.commandId.isNotBlank()) {
                showConfirmation(false)
            } else {
                statusText.text = "Only an awaiting or queued command can be cancelled."
                statusText.setTextColor(colors.ash)
            }
        }
        val close = actionButton("Close")
        close.setOnClickListener { collapseNudge() }
        nudgeView.addView(buttonRow(cancel, close), matchWidth())

        confirmationPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = drawable(colors.recessed, dp(12).toFloat(), colors.champagneDim)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            visibility = View.GONE
        }
        confirmationText = textView("", colors.ivory, 12f, R.font.geist, Int.MAX_VALUE).apply {
            ellipsize = null
        }
        val commandReview = ScrollView(this).apply {
            isFillViewport = true
            addView(
                confirmationText,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        confirmationPanel.addView(
            commandReview,
            matchWidth().apply {
                height = dp(180)
                bottomMargin = dp(8)
            }
        )
        confirmAction = actionButton("Confirm", primary = true)
        confirmAction.setOnClickListener {
            val approve = pendingAction ?: return@setOnClickListener
            confirmationPanel.visibility = View.GONE
            resolveLatest(approve)
        }
        val dismiss = actionButton("Back")
        dismiss.setOnClickListener {
            pendingAction = null
            confirmationPanel.visibility = View.GONE
        }
        confirmationPanel.addView(buttonRow(confirmAction, dismiss), matchWidth())
        nudgeView.addView(confirmationPanel, matchWidth().apply { topMargin = dp(10) })

        nudgeParams = WindowManager.LayoutParams(
            nudgeWidth(),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = safeTop + dp(8)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun observeExecution() {
        scope.launch {
            ExecutionStore.entries.collect { entries ->
                val latest = entries.firstOrNull()
                latestEntryId = latest?.id
                latestOutcome = latest?.outcome
                updateLatestReceipt()
            }
        }
    }

    private fun updateLatestReceipt() {
        val outcome = latestOutcome
        val entry = ExecutionStore.entries.value.firstOrNull { it.id == latestEntryId }
        if (entry != null) taskText.text = entry.prompt
        if (outcome != null) {
            statusText.text = outcome.statusLabel
            responseText.text = outcome.message
            val color = when (outcome.state) {
                CommandState.LOCAL_ANSWER, CommandState.BRAIN_ANSWER -> colors.champagne
                CommandState.LOCAL_EXECUTED, CommandState.COMPLETED, CommandState.SANDBOX_SUCCEEDED -> colors.sage
                CommandState.QUEUED, CommandState.APPROVAL -> colors.amber
                CommandState.CANCELLED -> colors.ash
                CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.SANDBOX_FAILED, CommandState.ERROR -> colors.oxide
            }
            statusText.setTextColor(color)
            statusDot.background = drawable(color, dp(4).toFloat())
            pillState.text = when (outcome.state) {
                CommandState.QUEUED -> "QUEUED"
                CommandState.APPROVAL -> "APPROVAL"
                CommandState.LOCAL_EXECUTED, CommandState.COMPLETED, CommandState.SANDBOX_SUCCEEDED -> "RECEIPT"
                CommandState.LOCAL_FAILED, CommandState.FAILED, CommandState.SANDBOX_FAILED, CommandState.ERROR -> "ATTENTION"
                else -> "ON DEVICE"
            }
            pillState.setTextColor(color)
        } else if (entry != null) {
            statusText.text = "Processor started · no result yet"
            responseText.text = "Waiting for an actual processor receipt."
            statusText.setTextColor(colors.champagne)
            statusDot.background = drawable(colors.champagne, dp(4).toFloat())
            pillState.text = "WORKING"
            pillState.setTextColor(colors.champagne)
        }
    }

    private fun expandNudge() {
        if (overlayOpen) return
        overlayOpen = true
        confirmationPanel.visibility = View.GONE
        pendingAction = null
        updateLatestReceipt()
        bubbleContainer.visibility = View.GONE
        nudgeParams.width = nudgeWidth()
        nudgeParams.y = safeTop + dp(8)
        try {
            windowManager.addView(nudgeView, nudgeParams)
            nudgeView.alpha = 0f
            nudgeView.scaleX = 0.96f
            nudgeView.scaleY = 0.96f
            nudgeView.animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(280)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()
            observeInsets(nudgeView, true)
            updateLatestReceipt()
        } catch (e: Exception) {
            overlayOpen = false
            bubbleContainer.visibility = View.VISIBLE
            statusText.text = "Nudge could not open: ${e.message}"
        }
    }

    private fun collapseNudge() {
        if (!overlayOpen) return
        overlayOpen = false
        stopListening()
        pendingAction = null
        confirmationPanel.visibility = View.GONE
        nudgeView.animate()
            .alpha(0f).scaleX(0.97f).scaleY(0.97f)
            .setDuration(180)
            .withEndAction {
                runCatching { windowManager.removeView(nudgeView) }
                bubbleContainer.visibility = View.VISIBLE
                positionBubbleAtCutout()
            }
            .start()
    }

    private fun submitInput(source: String) {
        val command = inputText.text?.toString()?.trim().orEmpty()
        if (command.isBlank()) {
            statusText.text = "Enter a request first."
            return
        }
        if (busy) return
        inputText.setText("")
        submit(command, source)
    }

    private fun submit(command: String, source: String) {
        if (busy) return
        busy = true
        val id = ExecutionStore.begin(command, AutonomyMode.AUTO, "Floating $source")
        latestEntryId = id
        latestOutcome = null
        statusText.text = "Processor started · no result yet"
        statusText.setTextColor(colors.champagne)
        taskText.text = command
        responseText.text = "Waiting for an actual processor receipt."
        scope.launch {
            try {
                val outcome = commandProcessor.process(command, speakResponse = true)
                ExecutionStore.complete(id, outcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Floating command failed: ${e.message}")
                val profile = OperatorProfileStore(applicationContext).profile
                ExecutionStore.complete(id, CommandOutcome("Could not confirm the request. Check history before retrying.", CommandState.ERROR, profile))
            } finally {
                busy = false
            }
        }
    }

    private fun showConfirmation(approve: Boolean) {
        val outcome = latestOutcome ?: return
        pendingAction = approve
        val prompt = ExecutionStore.entries.value.firstOrNull { it.id == latestEntryId }?.prompt.orEmpty()
        confirmationText.text = if (approve) {
            buildString {
                append("Approve this exact command?\n\nRequest:\n")
                append(prompt)
                append("\n\nReported actions:\n")
                if (outcome.actionReceipts.isEmpty()) {
                    append("No action details were returned.")
                } else {
                    outcome.actionReceipts.forEachIndexed { index, receipt ->
                        if (index > 0) append("\n\n")
                        append(index + 1).append(". ").append(receipt.label).append('\n')
                        append(receipt.reviewDetail.ifBlank { "Review details unavailable." })
                    }
                }
                if (!outcome.approvalReviewReady) {
                    append("\n\nApproval is disabled until every reported action includes review details.")
                }
                append("\n\nA queued result is not execution proof.")
            }
        } else {
            "Cancel this awaiting or queued command?\n\n$prompt"
        }
        confirmAction.text = if (approve) "Approve & run" else "Cancel command"
        confirmAction.isEnabled = !approve || outcome.approvalReviewReady
        confirmAction.alpha = if (confirmAction.isEnabled) 1f else 0.5f
        confirmationPanel.visibility = View.VISIBLE
    }

    private fun resolveLatest(approve: Boolean) {
        val id = latestEntryId ?: return
        val commandId = latestOutcome?.commandId.orEmpty()
        val state = latestOutcome?.state
        if (commandId.isBlank() || busy) return
        if (!approve && state != CommandState.APPROVAL && state != CommandState.QUEUED) return
        if (approve && latestOutcome?.approvalReviewReady != true) {
            statusText.text = "Approval is disabled until every reported action includes review details."
            statusText.setTextColor(colors.oxide)
            return
        }
        busy = true
        val action = if (approve) "Approval" else "Cancellation"
        ExecutionStore.event(id, "$action requested", "Waiting for the authenticated Brain response; no outcome is assumed.")
        statusText.text = "$action submitted; waiting for confirmation…"
        scope.launch {
            try {
                val client = MarcusApiClient(MarcusConfig(applicationContext))
                val response = if (approve) client.approveCommand(commandId) else client.cancelCommand(commandId)
                val outcome = commandActionOutcome(response, OperatorProfileStore(applicationContext).profile, approve)
                ExecutionStore.replaceOutcome(id, outcome, "$action result")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExecutionStore.event(id, "$action not confirmed", "Check command history before retrying. The previous receipt is preserved.")
                statusText.text = "$action could not be confirmed."
                statusText.setTextColor(colors.oxide)
            } finally {
                busy = false
            }
        }
    }

    private fun startListening() {
        if (busy) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            statusText.text = "Microphone permission is missing. Open Marcus → Settings → Device access."
            statusText.setTextColor(colors.amber)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = "Voice recognition is unavailable on this device. Type instead."
            statusText.setTextColor(colors.amber)
            return
        }
        stopListening()
        statusText.text = "Listening…"
        statusText.setTextColor(colors.champagne)
        responseText.text = ""
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() { statusText.text = "Speak now…" }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() { statusText.text = "Processing voice…" }
                    override fun onError(error: Int) {
                        statusText.text = "Voice recognition stopped (error $error). Tap Voice to retry."
                        statusText.setTextColor(colors.oxide)
                    }
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (spoken.isNotEmpty()) submit(spoken, "Voice") else {
                            statusText.text = "No speech was returned. Type instead."
                            statusText.setTextColor(colors.amber)
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, OperatorProfileStore(applicationContext).profile.language)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                startListening(intent)
            }
        } catch (e: Exception) {
            statusText.text = "Voice could not start: ${e.message}. Type instead."
            statusText.setTextColor(colors.oxide)
            stopListening()
        }
    }

    private fun stopListening() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun openConsole() {
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startActivity(intent) }
        collapseNudge()
    }

    private fun observeInsets(view: View, nudge: Boolean) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.navigationBars()
            )
            val cutoutInsets = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout())
            safeLeft = insets.left
            safeTop = insets.top
            safeRight = insets.right
            safeBottom = insets.bottom

            val cutoutRect = windowInsets.displayCutout?.boundingRects?.firstOrNull()
            cutoutCenterX = cutoutRect?.centerX()
            cutoutCenterY = cutoutRect?.centerY()
            if (cutoutRect == null && cutoutInsets.top > 0) {
                // Centered punch-hole fallback when the OEM does not expose bounds.
                cutoutCenterX = displayWidth() / 2
                cutoutCenterY = cutoutInsets.top / 2
            }

            if (nudge && overlayOpen) {
                nudgeParams.width = nudgeWidth()
                nudgeParams.y = safeTop + dp(8)
                runCatching { windowManager.updateViewLayout(nudgeView, nudgeParams) }
            } else if (!overlayOpen && ::bubbleParams.isInitialized) {
                if (bubbleMoved) {
                    constrainBubble()
                    runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
                } else {
                    positionBubbleAtCutout()
                }
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(view)
    }

    private fun positionBubbleAtCutout() {
        if (!::bubbleParams.isInitialized || overlayOpen || bubbleMoved) return
        val geometry = collapsedNudgeGeometry(
            displayWidth = displayWidth(),
            containerSize = bubbleParams.width,
            discSize = dp(32),
            cutoutCenterX = cutoutCenterX,
            cutoutCenterY = cutoutCenterY,
            safeTop = safeTop,
            fallbackMargin = dp(4)
        )
        bubbleParams.x = geometry.containerX
        bubbleParams.y = geometry.containerY
        runCatching { windowManager.updateViewLayout(bubbleContainer, bubbleParams) }
    }

    private fun constrainBubble() {
        if (!::bubbleParams.isInitialized) return
        val width = bubbleParams.width
        val height = bubbleParams.height
        val horizontalInset = (width - dp(32)) / 2
        val verticalInset = (height - dp(32)) / 2
        val minX = -horizontalInset
        val maxX = (displayWidth() - width + horizontalInset).coerceAtLeast(minX)
        val minY = -verticalInset
        val maxY = (displayHeight() - safeBottom - height + verticalInset).coerceAtLeast(minY)
        bubbleParams.x = bubbleParams.x.coerceIn(minX, maxX)
        bubbleParams.y = bubbleParams.y.coerceIn(minY, maxY)
    }

    private fun nudgeWidth(): Int = (displayWidth() - safeLeft - safeRight - dp(24)).coerceAtMost(dp(340)).coerceAtLeast(dp(260))
    private fun displayWidth(): Int = resources.displayMetrics.widthPixels
    private fun displayHeight(): Int = resources.displayMetrics.heightPixels
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun drawable(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke != null) setStroke(dp(1), stroke)
        backgroundColors[this] = color to stroke
    }

    private fun font(resource: Int): Typeface = ResourcesCompat.getFont(this, resource) ?: Typeface.DEFAULT

    private fun textView(text: String, color: Int, size: Float, fontResource: Int, maxLines: Int) = TextView(this).apply {
        this.text = text
        setTextColor(color)
        textSize = size
        typeface = font(fontResource)
        this.maxLines = maxLines
        ellipsize = TextUtils.TruncateAt.END
        setLineSpacing(0f, 1.15f)
    }

    private fun actionButton(text: String, primary: Boolean = false) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextColor(if (primary) colors.carbon else colors.softBrass)
        textSize = 10f
        typeface = font(R.font.ibm_plex_mono_medium)
        background = drawable(if (primary) colors.champagne else colors.recessed, dp(11).toFloat(), if (primary) null else colors.hairline)
        setPadding(dp(8), dp(10), dp(8), dp(10))
        minHeight = dp(40)
        isClickable = true
        isFocusable = true
    }

    private fun buttonRow(vararg buttons: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        buttons.forEachIndexed { index, button ->
            addView(button, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) leftMargin = dp(8)
            })
        }
    }

    private fun matchWidth() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "Marcus Floating Pill", NotificationManager.IMPORTANCE_LOW).apply {
                description = "User-initiated floating Marcus controls"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val consoleIntent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val console = PendingIntent.getActivity(this, 42, consoleIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this,
            43,
            Intent(this, FloatingChatHeadService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask_marcus)
            .setContentTitle("Marcus camera nudge")
            .setContentText("Tap the circle to expand and talk. Active while Android allows this foreground service.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("User-initiated overlay. Android may restrict or stop background work; voice and actions still require their normal permissions and approvals."))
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
        stopListening()
        MarcusVoiceEngine.stop(applicationContext)
        scope.cancel()
        if (::windowManager.isInitialized) {
            if (::nudgeView.isInitialized) runCatching { windowManager.removeView(nudgeView) }
            if (::bubbleContainer.isInitialized) runCatching { windowManager.removeView(bubbleContainer) }
        }
        super.onDestroy()
    }
}
