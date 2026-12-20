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
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.R
import com.jarvis.agent.WorkbenchEntry
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.commandActionOutcome
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** User-enabled, single-window Marcus companion with an orb, compact nudges, and an explicit card. */
class FloatingChatHeadService : Service() {
    private enum class ReviewMode { NONE, APPROVAL, CANCEL, QUICK_ACTION }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: FloatingNudgeOverlayView
    private lateinit var windowParams: WindowManager.LayoutParams

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commandProcessor by lazy { MarcusCommandProcessor(applicationContext) }
    private val catalog by lazy { AbilityCatalog(applicationContext) }
    private val config by lazy { MarcusConfig(applicationContext) }
    private val positionManager by lazy { DynamicIslandPositionManager(applicationContext) }
    private val stateMachine = FloatingNudgeStateMachine()
    private val pendingEvents = ArrayDeque<FloatingNudgeEvent>()
    private val pendingExecutionIds = ArrayDeque<String>()
    private val recentEventIds = ArrayDeque<String>()

    private var speechRecognizer: SpeechRecognizer? = null
    private var velocityTracker: VelocityTracker? = null
    private var autoHideJob: Job? = null
    private var viewAdded = false
    private var createdSuccessfully = false
    private var busy = false
    private var drainingPending = false

    private var latestWindowInsets: WindowInsetsCompat? = null

    private var gestureDragging = false
    private var gestureStartX = 0f
    private var gestureStartY = 0f

    private var executionInitialized = false
    private var observedLatestId: String? = null
    private var submissionId: String? = null
    private var displayedEntryId: String? = null
    private var displayedOutcome: CommandOutcome? = null
    private var retryPrompt: String? = null
    private var lastRenderedEntryId: String? = null
    private var lastRenderedOutcome: CommandOutcome? = null
    private var catalogActions: List<NudgeQuickAction> = emptyList()

    private var reviewMode = ReviewMode.NONE
    private var pendingQuickAction: NudgeQuickAction? = null

    companion object {
        private const val CHANNEL_ID = "jarvis_floating_companion_channel"
        private const val NOTIFICATION_ID = 142
        private const val ACTION_STOP = "com.jarvis.agent.STOP_FLOATING_COMPANION"
        private const val ACTION_RECALIBRATE = "com.jarvis.agent.RECALIBRATE_DYNAMIC_ISLAND"
        private const val MAX_PENDING_ITEMS = 4

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        fun start(context: Context): Boolean {
            if (!Settings.canDrawOverlays(context)) {
                MarcusLogStore.append("Floating companion not started: overlay permission is missing")
                return false
            }
            return try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, FloatingChatHeadService::class.java)
                )
                true
            } catch (e: Exception) {
                MarcusLogStore.append("Floating companion start rejected: ${e.message}")
                false
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingChatHeadService::class.java))
        }

        fun recalculate(context: Context) {
            if (!_running.value) return
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, FloatingChatHeadService::class.java).setAction(ACTION_RECALIBRATE)
                )
            }.onFailure { DynamicIslandDiagnosticsStore.reportError(it.message ?: "Recalculation failed") }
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
        try {
            MarcusVoiceEngine.init(applicationContext)
            overlayView = FloatingNudgeOverlayView(this).apply {
                onAction = ::handleAction
                onCatalogAction = ::onCatalogAction
            }
            overlayView.inputText.setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEND) {
                    submitInput()
                    true
                } else {
                    false
                }
            }
            createWindow()
            configureGestures()
            observeInsets()
            createdSuccessfully = true
            _running.value = true
            observeExecution()
            observeEvents()
            observeRuntimePolicy()
            refreshCatalogActions()
            render()
        } catch (e: Exception) {
            MarcusLogStore.append("Floating companion view failed: ${e.message}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Settings.canDrawOverlays(this) || !createdSuccessfully) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RECALIBRATE) updateWindowLayout()
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlayView.isInitialized) {
            overlayView.post { updateWindowLayout() }
        }
    }

    private fun createWindow() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val size = dp(64)
        val (initialPosition, initialError) = calculatePosition(size, size, expanded = false)
        windowParams = WindowManager.LayoutParams(
            initialPosition.width,
            initialPosition.height,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = initialPosition.windowX
            y = initialPosition.windowY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
        }
        windowManager.addView(overlayView, windowParams)
        viewAdded = true
        DynamicIslandDiagnosticsStore.updatePosition(initialPosition, initialError)
    }

    private fun observeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(overlayView) { _, windowInsets ->
            latestWindowInsets = windowInsets
            overlayView.post { updateWindowLayout() }
            windowInsets
        }
        ViewCompat.requestApplyInsets(overlayView)
    }

    private fun observeRuntimePolicy() {
        scope.launch {
            while (true) {
                delay(1_500L)
                val granted = Settings.canDrawOverlays(this@FloatingChatHeadService)
                if (shouldStopForOverlayPermission(granted, _running.value)) {
                    MarcusLogStore.append("Floating companion stopped: overlay permission was revoked")
                    stopSelf()
                    return@launch
                }
            }
        }
    }

    private fun observeEvents() {
        scope.launch {
            FloatingNudgeEvents.events.collect { event ->
                if (recentEventIds.contains(event.id)) return@collect
                recentEventIds.addLast(event.id)
                if (recentEventIds.size > 16) recentEventIds.removeFirst()
                if (!isFreshNudgeEvent(event.createdAt, System.currentTimeMillis())) return@collect
                if (canInterrupt()) {
                    presentEvent(event)
                } else {
                    enqueueEvent(event)
                }
            }
        }
    }

    private fun observeExecution() {
        scope.launch {
            ExecutionStore.entries.collect { entries ->
                val latest = entries.firstOrNull()
                if (!executionInitialized) {
                    executionInitialized = true
                    observedLatestId = latest?.id
                    return@collect
                }
                if (latest != null && latest.id != observedLatestId) {
                    observedLatestId = latest.id
                    if (latest.id == submissionId || canInterrupt()) {
                        presentExecutionIfChanged(latest)
                    } else {
                        enqueueExecution(latest.id)
                    }
                }
                val trackedId = submissionId ?: displayedEntryId
                if (trackedId != null) {
                    val tracked = entries.firstOrNull { it.id == trackedId }
                    if (tracked?.outcome != null &&
                        (tracked.id != lastRenderedEntryId || tracked.outcome != lastRenderedOutcome)
                    ) {
                        presentExecutionIfChanged(tracked)
                    }
                }
            }
        }
    }

    private fun canInterrupt(): Boolean {
        val model = stateMachine.model
        return reviewMode == ReviewMode.NONE && !model.busy && !model.persistent
    }

    private fun enqueueEvent(event: FloatingNudgeEvent) {
        if (pendingEvents.none { it.id == event.id }) pendingEvents.addLast(event)
        while (pendingEvents.size > MAX_PENDING_ITEMS) pendingEvents.removeFirst()
    }

    private fun enqueueExecution(id: String) {
        if (id !in pendingExecutionIds) pendingExecutionIds.addLast(id)
        while (pendingExecutionIds.size > MAX_PENDING_ITEMS) pendingExecutionIds.removeFirst()
    }

    private fun drainPending() {
        if (drainingPending || stateMachine.model.state != FloatingNudgeState.IDLE) return
        drainingPending = true
        try {
            while (stateMachine.model.state == FloatingNudgeState.IDLE && pendingExecutionIds.isNotEmpty()) {
                val id = pendingExecutionIds.removeFirst()
                val entry = ExecutionStore.entries.value.firstOrNull { it.id == id } ?: continue
                presentExecutionIfChanged(entry)
            }
            while (stateMachine.model.state == FloatingNudgeState.IDLE && pendingEvents.isNotEmpty()) {
                val event = pendingEvents.removeFirst()
                if (isFreshNudgeEvent(event.createdAt, System.currentTimeMillis())) presentEvent(event)
            }
        } finally {
            drainingPending = false
        }
    }

    private fun presentEvent(event: FloatingNudgeEvent) {
        val copy = nudgeEventCopy(event)
        clearDisplayedContext()
        stateMachine.update(
            FloatingNudgeState.NUDGE,
            message = copy.message,
            task = copy.task,
            detail = copy.detail,
            status = if (event.kind == FloatingNudgeEventKind.NOTIFICATION) "Notification" else "Update",
            busy = false,
            persistent = false,
            expanded = stateMachine.model.expanded
        )
        render()
    }

    private fun presentExecutionIfChanged(
        entry: WorkbenchEntry,
        force: Boolean = false,
        forceExpanded: Boolean? = null
    ) {
        if (!force && entry.id == lastRenderedEntryId && entry.outcome == lastRenderedOutcome) return
        lastRenderedEntryId = entry.id
        lastRenderedOutcome = entry.outcome
        presentExecution(entry, forceExpanded)
    }

    private fun presentExecution(entry: WorkbenchEntry, forceExpanded: Boolean? = null) {
        val outcome = entry.outcome
        if (outcome == null) presentThinking(entry, forceExpanded) else presentOutcome(entry, outcome, forceExpanded)
    }

    private fun presentThinking(entry: WorkbenchEntry, forceExpanded: Boolean? = null) {
        val latestEvent = entry.events.lastOrNull()
        displayedEntryId = entry.id
        displayedOutcome = null
        retryPrompt = null
        stateMachine.update(
            FloatingNudgeState.THINKING,
            message = "Thinking through the request",
            task = entry.prompt,
            detail = (latestEvent?.detail?.ifBlank { "Waiting for an actual processor receipt." }
                ?: "Waiting for an actual processor receipt.").take(4_000),
            status = "Thinking",
            busy = true,
            persistent = true,
            expanded = forceExpanded ?: stateMachine.model.expanded
        )
        render()
    }

    private fun presentOutcome(
        entry: WorkbenchEntry,
        outcome: CommandOutcome,
        forceExpanded: Boolean? = null
    ) {
        displayedEntryId = entry.id
        displayedOutcome = outcome
        retryPrompt = if (outcomeNudgeState(outcome) == FloatingNudgeState.ERROR) entry.prompt else null
        stateMachine.update(
            outcomeNudgeState(outcome),
            message = outcomeDisplayMessage(outcome),
            task = entry.prompt,
            detail = outcome.verification.ifBlank {
                "No separate verification was reported; inspect the receipt status and source."
            }.take(4_000),
            status = outcome.statusLabel,
            busy = false,
            persistent = outcomeIsPersistent(outcome),
            expanded = forceExpanded ?: stateMachine.model.expanded
        )
        refreshCatalogActions()
        render()
    }

    private fun render() {
        if (!createdSuccessfully || !::overlayView.isInitialized) return
        autoHideJob?.cancel()
        val model = stateMachine.model
        val actions = quickActionsFor(model.state, displayedOutcome, retryPrompt != null)
        overlayView.render(
            model = model,
            contextualActions = actions,
            catalogActions = catalogActions,
            receipts = if (model.expanded) receiptText() else ""
        )
        updateWindowLayout()
        if (shouldAutoHideNudge(model)) {
            autoHideJob = scope.launch {
                delay(autoHideDelayMillis(model))
                if (shouldAutoHideNudge(stateMachine.model)) hideToOrb()
            }
        }
        if (model.state == FloatingNudgeState.IDLE) drainPending()
    }

    private fun receiptText(): String {
        val outcome = displayedOutcome ?: return ""
        val raw = buildString {
            if (outcome.actionReceipts.isEmpty()) {
                append("NO ACTION RECEIPTS RETURNED")
            } else {
                outcome.actionReceipts.forEachIndexed { index, receipt ->
                    if (index > 0) append("\n\n")
                    append(index + 1).append(". ").append(receipt.label).append('\n')
                    append(receipt.receiptStatusLabel).append('\n')
                    append("Type: ").append(receipt.type.ifBlank { "not reported" }).append('\n')
                    append("Source: ").append(receipt.source.ifBlank { "not reported" }).append('\n')
                    append(receipt.detail.ifBlank { "No additional receipt detail." })
                }
            }
            append("\n\nVerification: ").append(outcome.verification.ifBlank { "not reported" })
        }
        return if (raw.length <= 6_000) raw else raw.take(6_000) + "\n… receipt text bounded in overlay"
    }

    private fun updateWindowLayout() {
        if (!viewAdded || !::windowParams.isInitialized) return
        val model = stateMachine.model
        val desiredWidth = when {
            model.expanded -> dp(380)
            model.state == FloatingNudgeState.IDLE -> dp(64)
            else -> dp(360)
        }
        val desiredHeight = when {
            model.expanded -> dp(640)
            model.state == FloatingNudgeState.IDLE -> dp(64)
            else -> dp(84)
        }
        val (position, error) = calculatePosition(
            desiredWidth,
            desiredHeight,
            expanded = model.expanded
        )
        windowParams.width = position.width
        windowParams.height = position.height
        windowParams.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        windowParams.x = position.windowX
        windowParams.y = position.windowY

        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!model.expanded) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (position.strategy == DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY) {
            flags = flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        }
        windowParams.flags = flags
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowParams.layoutInDisplayCutoutMode =
                if (position.strategy == DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            windowParams.layoutInDisplayCutoutMode =
                if (position.strategy == DynamicIslandStrategy.BEST_EFFORT_TOP_OVERLAY) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
        }
        windowParams.softInputMode = if (model.expanded) {
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        DynamicIslandDiagnosticsStore.updatePosition(position, error)
        updateLiveUpdateDiagnostic(model)
        runCatching { windowManager.updateViewLayout(overlayView, windowParams) }
            .onFailure { DynamicIslandDiagnosticsStore.reportError(it.message ?: "Window update rejected") }
        overlayView.post {
            if (!viewAdded) return@post
            val location = IntArray(2)
            overlayView.getLocationOnScreen(location)
            DynamicIslandDiagnosticsStore.updateMeasurement(
                left = location[0],
                top = location[1],
                width = overlayView.width,
                height = overlayView.height,
                visible = overlayView.windowVisibility == View.VISIBLE && overlayView.isShown
            )
        }
    }

    private fun calculatePosition(
        desiredWidth: Int,
        desiredHeight: Int,
        expanded: Boolean
    ): Pair<DynamicIslandPosition, String> {
        val mode = DynamicIslandSettings.mode(this)
        val offset = DynamicIslandSettings.calibrationOffsetDp(this)
        return try {
            positionManager.capture(
                latestWindowInsets,
                desiredWidth,
                desiredHeight,
                mode,
                offset,
                expanded
            ) to ""
        } catch (e: Exception) {
            val metrics = resources.displayMetrics
            val statusBar = systemDimension("status_bar_height")
            val navigationBar = systemDimension("navigation_bar_height")
            val fallback = computeDynamicIslandPosition(
                DynamicIslandGeometryInput(
                    displayWidth = metrics.widthPixels,
                    displayHeight = metrics.heightPixels,
                    density = metrics.density,
                    sdkInt = Build.VERSION.SDK_INT,
                    statusBarInsetTop = statusBar,
                    safeLeft = 0,
                    safeTop = statusBar,
                    safeRight = 0,
                    safeBottom = navigationBar,
                    desiredWidth = desiredWidth,
                    desiredHeight = desiredHeight,
                    mode = DynamicIslandMode.FALLBACK,
                    calibrationOffsetDp = offset,
                    expanded = expanded
                )
            )
            fallback to "Inset/cutout capture failed (${e.javaClass.simpleName}); system-dimension fallback is unverified on this OEM."
        }
    }

    private fun systemDimension(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun updateLiveUpdateDiagnostic(model: NudgeUiModel) {
        val purpose = if (model.task == "Voice" || model.state == FloatingNudgeState.LISTENING) {
            LiveUpdatePurpose.ACTIVE_VOICE
        } else {
            LiveUpdatePurpose.TASK_PROGRESS
        }
        DynamicIslandDiagnosticsStore.updateLiveUpdate(
            evaluateLiveUpdate(
                sdkInt = Build.VERSION.SDK_INT,
                purpose = purpose,
                userInitiated = true,
                active = model.busy,
                finite = true
            )
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureGestures() {
        overlayView.orb.setOnClickListener { expandCard() }
        overlayView.pill.setOnClickListener { expandCard() }
        overlayView.orb.setOnTouchListener { view, event -> handleGesture(view, event, true) }
        overlayView.pill.setOnTouchListener { view, event -> handleGesture(view, event, false) }
    }

    private fun handleGesture(view: View, event: MotionEvent, orb: Boolean): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureDragging = false
                gestureStartX = event.rawX
                gestureStartY = event.rawY
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain()
                velocityTracker?.addMovement(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(event)
                val dx = event.rawX - gestureStartX
                val dy = event.rawY - gestureStartY
                if (!gestureDragging && Math.hypot(dx.toDouble(), dy.toDouble()) > touchSlop()) {
                    gestureDragging = true
                }
                // Do not drag interactive content through cutouts/system bars. Apply only a
                // bounded dp calibration on release, then recompute the complete geometry.
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(event)
                if (!gestureDragging) {
                    view.performClick()
                } else {
                    velocityTracker?.computeCurrentVelocity(
                        1_000,
                        ViewConfiguration.get(this).scaledMaximumFlingVelocity.toFloat()
                    )
                    val velocityX = velocityTracker?.xVelocity ?: 0f
                    val velocityY = velocityTracker?.yVelocity ?: 0f
                    val dx = event.rawX - gestureStartX
                    val dy = event.rawY - gestureStartY
                    val model = stateMachine.model
                    val dismiss = !orb && canSwipeDismissNudge(model) && shouldDismissNudgeSwipe(
                        velocityX = velocityX,
                        velocityY = velocityY,
                        distanceX = dx,
                        state = model.state,
                        velocityThreshold = dp(650).toFloat(),
                        distanceThreshold = dp(40).toFloat()
                    )
                    if (dismiss) {
                        recycleVelocityTracker()
                        gestureDragging = false
                        dismissOverlay()
                        return true
                    }
                    if (!model.expanded && Math.abs(dy) > Math.abs(dx)) {
                        val density = resources.displayMetrics.density
                        val deltaDp = (dy / density).toInt()
                        DynamicIslandSettings.save(
                            this,
                            DynamicIslandSettings.mode(this),
                            DynamicIslandSettings.calibrationOffsetDp(this) + deltaDp
                        )
                    }
                    // Slow horizontal drags and all non-dismiss gestures return to the
                    // freshly computed top-centre anchor rather than retaining raw pixels.
                    updateWindowLayout()
                }
                recycleVelocityTracker()
                gestureDragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                recycleVelocityTracker()
                gestureDragging = false
                updateWindowLayout()
                return true
            }
        }
        return false
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun touchSlop(): Int = ViewConfiguration.get(this).scaledTouchSlop

    private fun expandCard() {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        closeReview()
        val entryId = displayedEntryId
        if (stateMachine.model.state == FloatingNudgeState.IDLE && entryId != null) {
            val entry = ExecutionStore.entries.value.firstOrNull { it.id == entryId }
            if (entry != null) {
                presentExecutionIfChanged(entry, force = true, forceExpanded = true)
                return
            }
            clearDisplayedContext()
        }
        stateMachine.expand()
        refreshCatalogActions()
        render()
    }

    private fun minimizeCard() {
        closeReview()
        stateMachine.minimize()
        render()
    }

    private fun hideToOrb() {
        closeReview()
        stateMachine.dismiss()
        render()
    }

    private fun dismissOverlay() {
        if (stateMachine.model.busy) return
        closeReview()
        stopListening()
        clearDisplayedContext()
        if (!busy) submissionId = null
        lastRenderedEntryId = null
        lastRenderedOutcome = null
        stateMachine.dismiss()
        render()
    }

    private fun clearDisplayedContext() {
        displayedEntryId = null
        displayedOutcome = null
        retryPrompt = null
    }

    private fun newRequest() {
        if (busy || stateMachine.model.busy || stateMachine.model.persistent) return
        closeReview()
        clearDisplayedContext()
        lastRenderedEntryId = null
        lastRenderedOutcome = null
        stateMachine.update(
            FloatingNudgeState.EXPANDED,
            message = "",
            task = "",
            detail = "Type, speak, or choose a real catalog example. Receipts appear only after the processor returns them.",
            status = "Assistant",
            busy = false,
            persistent = false,
            expanded = true
        )
        refreshCatalogActions()
        render()
        overlayView.focusInput()
    }

    private fun handleAction(action: String) {
        when {
            action == "minimize" -> minimizeCard()
            action == "send" -> submitInput()
            action == "voice" -> toggleListening()
            action == "screen_text" -> captureScreenText()
            action == "open" -> openConsole()
            action == "review_confirm" -> confirmReview()
            action == "review_back" -> closeReview()
            action.startsWith("context:") -> handleContextAction(action.removePrefix("context:"))
        }
    }

    private fun handleContextAction(action: String) {
        when (action) {
            "review" -> showApprovalReview(true)
            "cancel" -> showApprovalReview(false)
            "retry" -> {
                val prompt = retryPrompt ?: return
                submit(prompt, "Floating retry", allowPersistentRetry = true)
            }
            "dismiss" -> dismissOverlay()
            "new" -> newRequest()
            "open" -> openConsole()
            "minimize" -> minimizeCard()
            "stop_voice" -> stopListeningWithNudge()
        }
    }

    private fun openConsole() {
        closeReview()
        stopListening()
        val intent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { startActivity(intent) }
            .onSuccess { hideToOrb() }
            .onFailure {
                showError(
                    "Marcus could not open",
                    "Android rejected the explicit dashboard request: ${it.message}",
                    task = stateMachine.model.task
                )
            }
    }

    private fun refreshCatalogActions() {
        catalogActions = try {
            val phoneState = PhoneStateMonitor.collect(this)
            val brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank()
            val eligible = catalog.abilities.filter { ability ->
                catalog.attentionRequired(ability, phoneState, brainConfigured).isEmpty()
            }.map { it.id }.toSet()
            val outcome = displayedOutcome
            selectCatalogQuickActions(
                abilities = catalog.abilities,
                context = listOf(phoneState.activeApp, outcome?.message.orEmpty()).joinToString(" "),
                receiptTypes = outcome?.actionReceipts?.map { it.type }.orEmpty(),
                eligibleIds = eligible,
                limit = 3
            )
        } catch (e: Exception) {
            MarcusLogStore.append("Catalog quick actions unavailable: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private fun onCatalogAction(action: NudgeQuickAction) {
        if (busy || stateMachine.model.busy || stateMachine.model.persistent) return
        val abilityId = action.id.removePrefix("ability:")
        val ability = catalog.abilities.firstOrNull { it.id == abilityId }
        val prompt = action.prompt?.trim().orEmpty()
        if (ability == null || prompt.isEmpty()) {
            showError("Catalog action unavailable", "The catalog entry or its example could not be verified. Nothing was submitted.", task = "Catalog")
            return
        }
        val missing = try {
            val state = PhoneStateMonitor.collect(this)
            val brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank()
            catalog.attentionRequired(ability, state, brainConfigured)
        } catch (e: Exception) {
            showError(
                "Requirements could not be checked",
                "Android could not read the current device state. Nothing was submitted; check Device access and try again.",
                task = ability.name
            )
            return
        }
        if (missing.isNotEmpty()) {
            showError(
                "${ability.name} requirements not met",
                missing.joinToString(" · ") + ". Nothing was submitted.",
                task = ability.name
            )
            return
        }
        if (!action.requiresReview) {
            submit(prompt, "Floating catalog:$abilityId")
            return
        }
        pendingQuickAction = action
        reviewMode = ReviewMode.QUICK_ACTION
        val review = buildString {
            append("Send this exact catalog example?\n\nAbility: ").append(ability.name)
            append("\nRequest:\n").append(prompt)
            append("\n\nCatalog status: ").append(ability.status)
            append("\nExecution: ").append(ability.execution)
            if (ability.requirements.isNotEmpty()) {
                append("\n\nRequirements checked:\n")
                ability.requirements.forEach { append("• ").append(it).append('\n') }
            }
            append("\nNo action has been submitted. This review does not approve any later Brain action; the shared processor, approval gates, and receipts still apply.")
        }
        overlayView.showReview(review, "Reviewed · send", true)
    }

    private fun submitInput() {
        if (busy || stateMachine.model.busy || stateMachine.model.persistent) return
        val command = overlayView.inputText.text?.toString()?.trim().orEmpty()
        if (command.isBlank()) {
            stateMachine.update(
                FloatingNudgeState.NUDGE,
                message = "Enter a request first",
                task = "",
                detail = "Nothing was submitted.",
                status = "Input needed",
                busy = false,
                persistent = false,
                expanded = true
            )
            render()
            return
        }
        overlayView.inputText.setText("")
        submit(command, "Floating Text")
    }

    private fun submit(
        command: String,
        source: String,
        mode: AutonomyMode = AutonomyMode.AUTO,
        reviewConfirmed: Boolean = false,
        allowPersistentRetry: Boolean = false
    ) {
        if (busy || stateMachine.model.busy ||
            (stateMachine.model.persistent && !allowPersistentRetry)
        ) return
        val clean = command.trim()
        if (clean.isEmpty()) return
        closeReview()
        stopListening()
        clearDisplayedContext()
        busy = true
        val id = ExecutionStore.begin(clean, mode, source)
        submissionId = id
        observedLatestId = id
        displayedEntryId = id
        lastRenderedEntryId = id
        lastRenderedOutcome = null
        val entry = ExecutionStore.entries.value.first { it.id == id }
        presentThinking(entry)
        scope.launch {
            try {
                val outcome = commandProcessor.process(
                    rawInput = clean,
                    phoneState = PhoneStateMonitor.collect(this@FloatingChatHeadService),
                    speakResponse = true,
                    mode = mode,
                    reviewConfirmed = reviewConfirmed,
                    onPhase = { phase -> onCommandPhase(id, phase) }
                )
                ExecutionStore.complete(id, outcome)
                ExecutionStore.entries.value.firstOrNull { it.id == id }?.let {
                    presentExecutionIfChanged(it, force = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Floating command failed: ${e.message}")
                val outcome = CommandOutcome(
                    "Could not confirm the request. Check history before retrying; no success is assumed.",
                    CommandState.ERROR,
                    OperatorProfileStore(applicationContext).profile
                )
                ExecutionStore.complete(id, outcome)
                ExecutionStore.entries.value.firstOrNull { it.id == id }?.let {
                    presentExecutionIfChanged(it, force = true)
                }
            } finally {
                if (submissionId == id) submissionId = null
                busy = false
            }
        }
    }

    private fun onCommandPhase(id: String, phase: CommandProcessingPhase) {
        scope.launch {
            if (id != submissionId || displayedEntryId != id || displayedOutcome != null) return@launch
            when (phase) {
                CommandProcessingPhase.THINKING -> Unit
                CommandProcessingPhase.EXECUTING -> {
                    stateMachine.update(
                        FloatingNudgeState.EXECUTING,
                        message = "Executing the confirmed request",
                        task = stateMachine.model.task,
                        detail = "Waiting for an actual receipt; no real-world effect is assumed.",
                        status = "Executing",
                        busy = true,
                        persistent = true,
                        expanded = stateMachine.model.expanded
                    )
                    render()
                }
            }
        }
    }

    private fun showApprovalReview(approve: Boolean) {
        if (busy || stateMachine.model.busy) return
        val outcome = displayedOutcome ?: return
        val entry = ExecutionStore.entries.value.firstOrNull { it.id == displayedEntryId } ?: return
        if (approve && outcome.state != CommandState.APPROVAL) return
        if (!approve && outcome.state != CommandState.APPROVAL && outcome.state != CommandState.QUEUED) return
        pendingQuickAction = null
        reviewMode = if (approve) ReviewMode.APPROVAL else ReviewMode.CANCEL
        val text = if (approve) {
            buildString {
                append("Approve this exact command?\n\nRequest:\n").append(entry.prompt)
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
            "Cancel this awaiting or queued command?\n\n${entry.prompt}"
        }
        overlayView.showReview(
            text,
            if (approve) "Approve & run" else "Cancel command",
            !approve || outcome.approvalReviewReady
        )
    }

    private fun confirmReview() {
        when (reviewMode) {
            ReviewMode.QUICK_ACTION -> {
                val action = pendingQuickAction ?: return
                val abilityId = action.id.removePrefix("ability:")
                val prompt = action.prompt ?: return
                closeReview()
                submit(
                    prompt,
                    "Floating catalog review:$abilityId",
                    mode = AutonomyMode.ASK,
                    reviewConfirmed = true
                )
            }
            ReviewMode.APPROVAL -> {
                closeReview()
                resolveLatest(true)
            }
            ReviewMode.CANCEL -> {
                closeReview()
                resolveLatest(false)
            }
            ReviewMode.NONE -> Unit
        }
    }

    private fun closeReview() {
        reviewMode = ReviewMode.NONE
        pendingQuickAction = null
        if (::overlayView.isInitialized) overlayView.hideReview()
    }

    private fun resolveLatest(approve: Boolean) {
        if (busy || stateMachine.model.busy) return
        val id = displayedEntryId ?: return
        val outcome = displayedOutcome ?: return
        val commandId = outcome.commandId
        val state = outcome.state
        if (commandId.isBlank()) return
        if (!approve && state != CommandState.APPROVAL && state != CommandState.QUEUED) return
        if (approve && (state != CommandState.APPROVAL || !outcome.approvalReviewReady)) return
        val action = if (approve) "Approval" else "Cancellation"
        busy = true
        submissionId = id
        ExecutionStore.event(id, "$action requested", "Waiting for the authenticated Brain response; no outcome is assumed.")
        stateMachine.update(
            FloatingNudgeState.THINKING,
            message = "$action submitted; waiting for confirmation",
            task = stateMachine.model.task,
            detail = "The previous receipt is preserved until the Brain returns a new outcome.",
            status = action,
            busy = true,
            persistent = true,
            expanded = true
        )
        render()
        scope.launch {
            try {
                val client = MarcusApiClient(config)
                val response = if (approve) client.approveCommand(commandId) else client.cancelCommand(commandId)
                val newOutcome = commandActionOutcome(
                    response,
                    OperatorProfileStore(applicationContext).profile,
                    approve
                )
                ExecutionStore.replaceOutcome(id, newOutcome, "$action result")
                ExecutionStore.entries.value.firstOrNull { it.id == id }?.let {
                    presentExecutionIfChanged(it, force = true, forceExpanded = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ExecutionStore.event(
                    id,
                    "$action not confirmed",
                    "Check command history before retrying. The previous receipt is preserved."
                )
                showError(
                    "$action could not be confirmed",
                    "Check command history before retrying. The previous receipt is preserved; no new outcome is assumed.",
                    task = stateMachine.model.task,
                    preserveContext = true
                )
            } finally {
                if (submissionId == id) submissionId = null
                busy = false
            }
        }
    }

    private fun toggleListening() {
        if (stateMachine.model.state == FloatingNudgeState.LISTENING) {
            stopListeningWithNudge()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        if (busy || stateMachine.model.busy) return
        val retryingVoiceError = stateMachine.model.state == FloatingNudgeState.ERROR &&
            stateMachine.model.task == "Voice"
        if (stateMachine.model.persistent && !retryingVoiceError) return
        closeReview()
        clearDisplayedContext()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showError(
                "Microphone permission is missing",
                "Open Marcus → Settings → Device access. No audio was recorded and no command was submitted.",
                task = "Voice"
            )
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showError(
                "Voice recognition is unavailable",
                "Android reported no recognizer. Dismiss this message and type instead; no command was submitted.",
                task = "Voice"
            )
            return
        }
        stopListening()
        stateMachine.update(
            FloatingNudgeState.LISTENING,
            message = "Listening…",
            task = "Voice",
            detail = "Tap-to-talk only. No command is submitted until Android returns speech.",
            status = "Listening",
            busy = true,
            persistent = true,
            expanded = stateMachine.model.expanded
        )
        render()
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {
                        stateMachine.update(
                            FloatingNudgeState.LISTENING,
                            message = "Speak now…",
                            task = "Voice",
                            detail = "Tap Stop listening to cancel without submitting.",
                            status = "Listening",
                            busy = true,
                            persistent = true,
                            expanded = stateMachine.model.expanded
                        )
                        render()
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        stateMachine.update(
                            FloatingNudgeState.THINKING,
                            message = "Processing voice…",
                            task = "Voice",
                            detail = "Waiting for Android's recognition result.",
                            status = "Thinking",
                            busy = true,
                            persistent = true,
                            expanded = stateMachine.model.expanded
                        )
                        render()
                    }
                    override fun onError(error: Int) {
                        stopListening()
                        showError(
                            "Voice recognition stopped",
                            "Android reported error $error. No command was submitted. Tap Voice to retry, or dismiss and type instead.",
                            task = "Voice"
                        )
                    }
                    override fun onResults(results: Bundle?) {
                        stopListening()
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()?.trim().orEmpty()
                        if (spoken.isEmpty()) {
                            showError(
                                "No speech was returned",
                                "No command was submitted. Tap Voice to retry, or dismiss and type instead.",
                                task = "Voice"
                            )
                            return
                        }
                        stateMachine.update(
                            FloatingNudgeState.NUDGE,
                            message = "Voice captured",
                            task = "Voice",
                            detail = "Submitting the recognized text to the shared processor.",
                            status = "Voice captured",
                            busy = false,
                            persistent = false,
                            expanded = stateMachine.model.expanded
                        )
                        submit(spoken, "Floating Voice")
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE,
                        OperatorProfileStore(applicationContext).profile.language
                    )
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                startListening(intent)
            }
        } catch (e: Exception) {
            stopListening()
            showError(
                "Voice could not start",
                "Android rejected the recognizer: ${e.message}. No command was submitted; dismiss and type instead.",
                task = "Voice"
            )
        }
    }

    private fun stopListeningWithNudge() {
        stopListening()
        clearDisplayedContext()
        stateMachine.update(
            FloatingNudgeState.NUDGE,
            message = "Listening stopped",
            task = "Voice",
            detail = "No command was submitted.",
            status = "Stopped",
            busy = false,
            persistent = false,
            expanded = stateMachine.model.expanded
        )
        render()
    }

    private fun stopListening() {
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    private fun captureScreenText() {
        if (busy || stateMachine.model.busy || stateMachine.model.persistent) return
        closeReview()
        clearDisplayedContext()
        val result = MarcusAccessibilityService.captureLocalScreenText()
        when (result.status) {
            ScreenTextStatus.SUCCESS -> {
                val summary = result.summary ?: return
                stateMachine.update(
                    FloatingNudgeState.RESULT,
                    message = "Screen text captured locally",
                    task = result.packageName.ifBlank { "Current window" },
                    detail = summary.text + "\n\n" + result.message,
                    status = "Local text",
                    busy = false,
                    persistent = false,
                    expanded = true
                )
                render()
            }
            ScreenTextStatus.EMPTY -> {
                stateMachine.update(
                    FloatingNudgeState.NUDGE,
                    message = "No readable screen text",
                    task = "Screen text",
                    detail = result.message,
                    status = "No text",
                    busy = false,
                    persistent = false,
                    expanded = true
                )
                render()
            }
            ScreenTextStatus.UNAVAILABLE,
            ScreenTextStatus.ERROR -> showError(
                "Screen text unavailable",
                result.message + " Dismiss this message before trying again.",
                task = "Screen text"
            )
        }
    }

    private fun showError(
        message: String,
        detail: String,
        task: String = stateMachine.model.task,
        preserveContext: Boolean = false
    ) {
        if (!preserveContext) clearDisplayedContext()
        retryPrompt = null
        stateMachine.update(
            FloatingNudgeState.ERROR,
            message = message,
            task = task,
            detail = detail.take(4_000),
            status = "Attention",
            busy = false,
            persistent = true,
            expanded = stateMachine.model.expanded
        )
        render()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Marcus Companion",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "User-initiated floating companion orb and compact nudges"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val consoleIntent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val console = PendingIntent.getActivity(
            this,
            42,
            consoleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            43,
            Intent(this, FloatingChatHeadService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask_marcus)
            .setContentTitle("Marcus companion orb")
            .setContentText("Tap the orb for quick actions. Approvals and errors stay until reviewed.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "User-initiated overlay with real reminders, generic other-app notification nudges, and shared command receipts. Android may restrict or stop background work; voice, screen text, and actions still require their normal permissions and approvals."
            ))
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
        createdSuccessfully = false
        autoHideJob?.cancel()
        DynamicIslandDiagnosticsStore.markStopped()
        stopListening()
        recycleVelocityTracker()
        MarcusVoiceEngine.stop(applicationContext)
        scope.cancel()
        if (viewAdded && ::windowManager.isInitialized) {
            runCatching { windowManager.removeView(overlayView) }
            viewAdded = false
        }
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
