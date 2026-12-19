package com.jarvis.agent

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.data.verificationSummary
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandActionReceipt
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.MarcusCommandProcessor
import com.jarvis.agent.service.MarcusForegroundService
import com.jarvis.agent.service.MarcusVoiceEngine
import com.jarvis.agent.service.PhoneStateMonitor
import com.jarvis.agent.service.StarkPhoneState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private data class ReviewRequest(val prompt: String, val mode: AutonomyMode, val source: String)
private data class CommandActionRequest(val entry: WorkbenchEntry, val approve: Boolean)

@Composable
fun MarcusApp(config: MarcusConfig, openConsole: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(pageCount = { 2 })
    val logs by MarcusLogStore.logs.collectAsState()
    val executionEntries by ExecutionStore.entries.collectAsState()
    val overlayRunning by FloatingChatHeadService.running.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    var brainUrl by remember { mutableStateOf(config.brainUrl) }
    var pairingToken by remember { mutableStateOf(config.pairingToken) }
    var voiceFeedback by remember { mutableStateOf(config.voiceFeedback) }
    var localFirst by remember { mutableStateOf(config.localFirst) }
    val profileStore = remember { OperatorProfileStore(context) }
    var operatorProfile by remember { mutableStateOf(profileStore.profile) }
    val abilityCatalog = remember { AbilityCatalog(context) }
    val commandProcessor = remember { MarcusCommandProcessor(context) }
    var commandText by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(AutonomyMode.AUTO) }
    var statusMessage by rememberSaveable { mutableStateOf("Local Marcus controls are ready.") }
    var busy by remember { mutableStateOf(false) }
    var phoneState by remember { mutableStateOf(PhoneStateMonitor.collect(context)) }
    var permTick by remember { mutableIntStateOf(0) }
    var configRevision by remember { mutableIntStateOf(0) }
    var pendingReview by remember { mutableStateOf<ReviewRequest?>(null) }
    var pendingCommandAction by remember { mutableStateOf<CommandActionRequest?>(null) }
    var headquartersRequest by remember { mutableStateOf<HeadquartersRequest?>(null) }
    var bootPlayed by rememberSaveable { mutableStateOf(false) }
    val bootAlpha by animateFloatAsState(targetValue = if (bootPlayed) 1f else 0f, animationSpec = tween(1200), label = "restrained-boot")

    LaunchedEffect(openConsole) {
        if (openConsole) pagerState.scrollToPage(0)
    }
    LaunchedEffect(Unit) {
        if (!bootPlayed) {
            delay(80)
            bootPlayed = true
        }
        while (true) {
            delay(5_000L)
            phoneState = PhoneStateMonitor.collect(context)
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permTick++
                phoneState = PhoneStateMonitor.collect(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    permTick.let { }
    configRevision.let { }

    val brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank()
    val pairingPaused = config.pairingPaused
    var modelLabel by remember { mutableStateOf(if (brainConfigured) "Checking model status…" else "Setup needed") }
    LaunchedEffect(configRevision, brainConfigured) {
        if (!brainConfigured) {
            modelLabel = "Setup needed"
        } else {
            modelLabel = "Checking model status…"
            try {
                modelLabel = modelStatusLabel(MarcusApiClient(config).modelStatus())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                modelLabel = if (config.pairingPaused) "Pairing needed" else "Status unavailable"
            }
        }
    }

    fun executeRequest(prompt: String, requestMode: AutonomyMode, source: String, reviewConfirmed: Boolean = false) {
        if (busy) return
        val id = ExecutionStore.begin(prompt, requestMode, source)
        busy = true
        statusMessage = if (requestMode == AutonomyMode.DEVICE) "Checking the recognized on-phone command path…" else "Submitting through the validated command processor…"
        scope.launch {
            try {
                if (reviewConfirmed) ExecutionStore.event(id, "Review confirmed", "The reviewed request was released to the existing processor; sensitive cloud steps can still require approval.")
                ExecutionStore.event(id, "Processor started", if (requestMode == AutonomyMode.DEVICE) "Local parser only · no cloud submission" else "Validating local and authenticated Brain paths")
                val result = commandProcessor.process(
                    rawInput = prompt,
                    phoneState = phoneState,
                    speakResponse = true,
                    mode = requestMode,
                    reviewConfirmed = reviewConfirmed
                )
                ExecutionStore.complete(id, result)
                statusMessage = result.message
                if (result.state != CommandState.ERROR) commandText = ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Console command error: ${e.message}")
                val error = CommandOutcome(
                    "Marcus could not confirm that request. Check command history before retrying; no success is assumed.",
                    CommandState.ERROR,
                    operatorProfile
                )
                ExecutionStore.complete(id, error)
                statusMessage = error.message
            } finally {
                busy = false
            }
        }
    }

    fun openTool(tool: String, input: String = "") {
        headquartersRequest = HeadquartersRequest(tool, input, System.nanoTime())
        scope.launch { pagerState.animateScrollToPage(1) }
    }

    fun submitCommand(raw: String, source: String = "Text") {
        val prompt = raw.trim()
        if (prompt.isBlank() || busy) return
        commandText = prompt
        if (mode == AutonomyMode.CODE) {
            openTool("Skills", prompt)
            statusMessage = "Code runner opened. No code was submitted."
            return
        }
        if (mode.requiresReview) {
            pendingReview = ReviewRequest(prompt, mode, source)
            return
        }
        executeRequest(prompt, mode, source)
    }

    val runtimePermsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permTick++
        phoneState = PhoneStateMonitor.collect(context)
        MarcusLogStore.append("Updated runtime permissions")
    }
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotEmpty()) {
                commandText = spoken
                MarcusLogStore.append("Voice heard: \"$spoken\"")
                submitCommand(spoken, "Voice")
            }
        }
    }

    fun launchVoice() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, operatorProfile.language)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Marcus")
            }
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            statusMessage = "Voice input is unavailable: ${e.message}. Type your request instead."
            MarcusLogStore.append("Voice input unavailable: ${e.message}")
        }
    }

    fun resolveCommand(entry: WorkbenchEntry, approve: Boolean) {
        val commandId = entry.outcome?.commandId.orEmpty()
        if (commandId.isBlank() || busy) return
        busy = true
        val action = if (approve) "Approval" else "Cancellation"
        ExecutionStore.event(entry.id, "$action requested", "Waiting for the authenticated Brain response; no outcome is assumed.")
        statusMessage = "$action submitted; waiting for confirmation…"
        scope.launch {
            try {
                val client = MarcusApiClient(config)
                val response = if (approve) client.approveCommand(commandId) else client.cancelCommand(commandId)
                val outcome = commandActionOutcome(response, operatorProfile, approve)
                ExecutionStore.replaceOutcome(entry.id, outcome, "$action result")
                statusMessage = outcome.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("$action unconfirmed for $commandId: ${e.message}")
                ExecutionStore.event(entry.id, "$action not confirmed", "Check command history before retrying. The previous receipt is preserved.")
                statusMessage = "$action could not be confirmed. Check command history before retrying."
            } finally {
                busy = false
            }
        }
    }

    fun saveConnection() {
        config.brainUrl = brainUrl
        config.pairingToken = pairingToken
        configRevision++
        scope.launch {
            try {
                val latest = PhoneStateMonitor.collect(context)
                phoneState = latest
                MarcusApiClient(config).registerDevice(
                    PhoneStateMonitor.telemetryJson(latest),
                    PhoneStateMonitor.capabilitiesJson(latest),
                    operatorProfile
                )
                configRevision++
                statusMessage = "Device registered and telemetry accepted. Background bridge start is requested; heartbeat acknowledgement is separate."
                MarcusLogStore.append("Registered with $brainUrl")
                try {
                    MarcusForegroundService.start(context)
                } catch (e: Exception) {
                    MarcusLogStore.append("Background bridge start failed after registration: ${e.message}")
                    statusMessage = "Device registration was accepted, but the background bridge could not be started: ${e.message}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                configRevision++
                statusMessage = "Connection not confirmed: ${e.message}"
                MarcusLogStore.append("Pair error: ${e.message}")
            }
        }
    }

    fun toggleOverlay() {
        if (overlayRunning) {
            FloatingChatHeadService.stop(context)
            statusMessage = "Floating pill stop requested."
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            statusMessage = "Grant Display over other apps access, then return to enable the pill."
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
            }.onFailure { statusMessage = "Overlay settings are unavailable: ${it.message}" }
            return
        }
        val started = FloatingChatHeadService.start(context)
        statusMessage = if (started) "Floating pill foreground start requested." else "Floating pill could not be started. Check overlay permission and background restrictions."
    }

    Column(modifier = Modifier.fillMaxSize().background(HudColors.Carbon)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                MarcusMonogram(size = 36)
                Column {
                    Text("Marcus", fontFamily = MarcusFonts.Editorial, fontSize = 25.sp, color = HudColors.Ivory)
                    Text(if (pagerState.currentPage == 0) "AGENT CONSOLE" else "HEADQUARTERS", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, letterSpacing = 1.1.sp, color = HudColors.Muted)
                }
            }
            Row(
                modifier = Modifier.background(HudColors.Recessed, RoundedCornerShape(12.dp)).padding(horizontal = 9.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.size(6.dp).background(if (pairingPaused) HudColors.Amber else HudColors.Sage, CircleShape))
                Text(if (pairingPaused) "ON DEVICE" else "BRAIN CONFIGURED", fontFamily = MarcusFonts.Mono, fontSize = 8.sp, color = if (pairingPaused) HudColors.Amber else HudColors.Sage)
            }
        }
        Row(modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            listOf("Console", "Headquarters").forEachIndexed { index, label ->
                Column(
                    modifier = Modifier.tactileClickable { scope.launch { pagerState.animateScrollToPage(index) } }.padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(label, fontFamily = MarcusFonts.Mono, fontSize = 9.sp, color = if (pagerState.currentPage == index) HudColors.SoftBrass else HudColors.Muted)
                    Box(modifier = Modifier.width(34.dp).height(2.dp).background(if (pagerState.currentPage == index) HudColors.Champagne else HudColors.Hairline, RoundedCornerShape(2.dp)))
                }
            }
        }
        HorizontalDivider(color = HudColors.Hairline)
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.weight(1f).fillMaxWidth().graphicsLayer {
                alpha = bootAlpha
                translationY = (1f - bootAlpha) * 8.dp.toPx()
            }
        ) { page ->
            if (page == 0) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    item("console") {
                        AgentConsolePage(
                            phoneState = phoneState,
                            operatorProfile = operatorProfile,
                            brainConfigured = brainConfigured,
                            pairingPaused = pairingPaused,
                            modelLabel = modelLabel,
                            voiceEnabled = voiceFeedback,
                            commandText = commandText,
                            onCommandTextChange = { commandText = it },
                            mode = mode,
                            onModeChange = { mode = it },
                            busy = busy,
                            entries = executionEntries,
                            statusMessage = statusMessage,
                            onSubmit = { submitCommand(it) },
                            onVoice = ::launchVoice,
                            onOpenCode = { openTool("Skills", it) },
                            onOpenSetup = { openTool("Setup") },
                            onOpenAbilities = { openTool("Abilities") },
                            onApprove = { pendingCommandAction = CommandActionRequest(it, true) },
                            onCancel = { pendingCommandAction = CommandActionRequest(it, false) },
                            onReplay = { MarcusVoiceEngine.speak(context, it.message, operatorProfile.language) },
                            onStopVoice = { MarcusVoiceEngine.stop(context) }
                        )
                    }
                }
            } else {
                HeadquartersPage(
                    config = config,
                    phoneState = phoneState,
                    operatorProfile = operatorProfile,
                    abilityCatalog = abilityCatalog,
                    brainUrl = brainUrl,
                    onBrainUrlChange = { brainUrl = it },
                    pairingToken = pairingToken,
                    onPairingTokenChange = { pairingToken = it },
                    brainConfigured = brainConfigured,
                    pairingPaused = pairingPaused,
                    modelLabel = modelLabel,
                    voiceFeedback = voiceFeedback,
                    onVoiceFeedbackChange = { voiceFeedback = it; config.voiceFeedback = it },
                    localFirst = localFirst,
                    onLocalFirstChange = { localFirst = it; config.localFirst = it },
                    logs = logs,
                    statusMessage = statusMessage,
                    overlayRunning = overlayRunning,
                    overlayPermission = phoneState.overlay,
                    request = headquartersRequest,
                    onRequestHandled = { headquartersRequest = null },
                    onProfileChange = {
                        operatorProfile = it
                        profileStore.profile = it
                        MarcusLogStore.append("Operator profile updated")
                    },
                    onSaveConnection = ::saveConnection,
                    onToggleOverlay = ::toggleOverlay,
                    onRequestPermissions = { runtimePermsLauncher.launch(it) },
                    onRunRoutine = { command ->
                        scope.launch {
                            pagerState.animateScrollToPage(0)
                            submitCommand(command, "Routine")
                        }
                    },
                    onUseCommand = { command ->
                        scope.launch {
                            pagerState.animateScrollToPage(0)
                            submitCommand(command, "Ability")
                        }
                    },
                    onStatus = { statusMessage = it }
                )
            }
        }
    }

    pendingReview?.let { review ->
        AlertDialog(
            onDismissRequest = { if (!busy) pendingReview = null },
            containerColor = HudColors.Graphite,
            title = { Text("Review ${review.mode.label} request", fontFamily = MarcusFonts.Editorial, fontSize = 27.sp, color = HudColors.Ivory) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(review.prompt, color = HudColors.Ivory, fontSize = 15.sp, lineHeight = 22.sp)
                    Text(review.mode.description, color = HudColors.Ash, fontSize = 12.sp, lineHeight = 18.sp)
                    Text("Confirming releases this request to the existing processor. Sensitive cloud actions can still wait for a separate explicit approval; delivery and real-world effects are never assumed.", color = HudColors.Amber, fontSize = 11.sp, lineHeight = 17.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingReview = null
                    executeRequest(review.prompt, review.mode, review.source, reviewConfirmed = true)
                }) { Text("Confirm request", color = HudColors.Champagne, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { pendingReview = null }) { Text("Keep editing", color = HudColors.Ash) } }
        )
    }

    pendingCommandAction?.let { action ->
        val outcome = action.entry.outcome
        AlertDialog(
            onDismissRequest = { if (!busy) pendingCommandAction = null },
            containerColor = HudColors.Graphite,
            title = { Text(if (action.approve) "Approve this command?" else "Cancel this command?", fontFamily = MarcusFonts.Editorial, fontSize = 27.sp, color = HudColors.Ivory) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(action.entry.prompt, color = HudColors.Ivory, fontSize = 15.sp, lineHeight = 22.sp)
                    if (outcome?.commandId?.isNotBlank() == true) Text(outcome.commandId, fontFamily = MarcusFonts.Mono, fontSize = 10.sp, color = HudColors.Ash, softWrap = true)
                    outcome?.actionReceipts?.forEach { receipt ->
                        Text("${receipt.label} · ${receipt.receiptStatusLabel}", color = HudColors.Ash, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    Text(
                        if (action.approve) "Approval releases the reviewed actions. A queued response is not proof that Android executed them."
                        else "Cancellation is accepted only for a command still awaiting approval or queued. An executing or completed command cannot be rewritten by this dialog.",
                        color = HudColors.Amber,
                        fontSize = 11.sp,
                        lineHeight = 17.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingCommandAction = null
                    resolveCommand(action.entry, action.approve)
                }, enabled = !busy) { Text(if (action.approve) "Approve & run" else "Cancel command", color = if (action.approve) HudColors.Champagne else HudColors.Oxide) }
            },
            dismissButton = { TextButton(onClick = { pendingCommandAction = null }, enabled = !busy) { Text("Back", color = HudColors.Ash) } }
        )
    }
}

private fun modelStatusLabel(response: JSONObject): String {
    val config = response.optJSONObject("config") ?: return "Status unavailable"
    if (!config.optBoolean("enabled", false)) return "Not configured"
    val route = config.optJSONObject("models")?.optJSONObject("smart")
        ?: return "Smart route not reported"
    if (!route.has("configured")) return "Route configuration not reported"
    if (!route.optBoolean("configured", false)) return "Smart route not configured"
    val provider = route.optString("provider", "").orEmpty()
    val model = route.optString("model", "").orEmpty()
    return when {
        provider.isNotBlank() && model.isNotBlank() -> "$provider · $model · configured"
        model.isNotBlank() -> "$model · configured"
        else -> "Smart route configured"
    }
}

internal fun commandActionOutcome(response: JSONObject, profile: OperatorProfile, approve: Boolean): CommandOutcome {
    val command = response.optJSONObject("command") ?: JSONObject()
    val status = command.optString("status", "not reported")
    val result = command.optString("result_message", "")
    val state = when (status) {
        "awaiting_approval" -> CommandState.APPROVAL
        "queued" -> CommandState.QUEUED
        "completed" -> CommandState.COMPLETED
        "cancelled" -> CommandState.CANCELLED
        "failed" -> CommandState.FAILED
        else -> CommandState.BRAIN_ANSWER
    }
    val message = when {
        approve && status == "queued" -> "Approval accepted. $result Execution is not confirmed until this phone acknowledges it."
        approve && status == "completed" -> "Brain reported completed after approval. $result"
        approve && status == "failed" -> "Brain reported failed after approval. $result"
        !approve && status == "cancelled" -> "Command cancelled. $result"
        else -> "Command status: $status. ${result.ifBlank { "No additional result was reported." }}"
    }
    return CommandOutcome(
        message = message,
        state = state,
        profile = profile,
        commandId = command.optString("id", ""),
        actionReceipts = actionReceipts(command.optJSONArray("actions") ?: JSONArray()),
        verification = verificationSummary(command.optJSONObject("verification"))
    )
}

private fun actionReceipts(json: JSONArray): List<CommandActionReceipt> = (0 until json.length()).mapNotNull { index ->
    val action = json.optJSONObject(index) ?: return@mapNotNull null
    CommandActionReceipt(
        label = action.optString("label", action.optString("type", "Action")),
        type = action.optString("type", ""),
        status = action.optString("status", "not reported"),
        detail = action.optString("detail", action.optString("result_message", "")),
        source = action.optString("receiptSource", "")
    )
}
