package com.jarvis.agent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.data.PairingIdentity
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
import com.jarvis.agent.service.successfulActionReceipts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class SandboxCheck(
    val ready: Boolean,
    val label: String,
    val notice: String
)

@Composable
fun MarcusApp(
    config: MarcusConfig,
    openConsole: Boolean = false,
    themeMode: MarcusThemeMode = config.themeMode,
    onThemeModeChange: (MarcusThemeMode) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val entries by ExecutionStore.entries.collectAsState()
    val overlayRunning by FloatingChatHeadService.running.collectAsState()
    val profileStore = remember { OperatorProfileStore(context) }
    val commandProcessor = remember { MarcusCommandProcessor(context) }

    var operatorProfile by remember { mutableStateOf(profileStore.profile) }
    var commandText by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var activeEntryId by remember { mutableStateOf<String?>(null) }
    var chatNotice by rememberSaveable { mutableStateOf("") }
    var settingsStatus by rememberSaveable { mutableStateOf("") }
    var settingsOpen by remember { mutableStateOf(false) }
    var phoneState by remember { mutableStateOf(PhoneStateMonitor.collect(context)) }
    var pairingPaused by remember { mutableStateOf(config.pairingPaused) }
    var sandboxMode by rememberSaveable { mutableStateOf(false) }
    var sandboxReady by remember { mutableStateOf(false) }
    var sandboxStatusLabel by remember { mutableStateOf("Setup required / not connected") }
    var pendingSandboxCommand by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCommandApprovalId by rememberSaveable { mutableStateOf<String?>(null) }
    var sandboxStatusGeneration by remember { mutableStateOf(0) }

    // The intent extra keeps its compatibility name; every launch now opens the same chat.
    LaunchedEffect(openConsole) {
        if (openConsole) settingsOpen = false
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                phoneState = PhoneStateMonitor.collect(context)
                pairingPaused = config.pairingPaused
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun executeRequest(prompt: String, source: String = "Text") {
        if (busy) return
        val id = ExecutionStore.begin(prompt, AutonomyMode.AUTO, source)
        val latestPhoneState = PhoneStateMonitor.collect(context)
        phoneState = latestPhoneState
        activeEntryId = id
        busy = true
        chatNotice = ""
        scope.launch {
            try {
                ExecutionStore.event(
                    id,
                    "Processor started",
                    "Validating local and authenticated Brain paths; no result is assumed yet."
                )
                val result = commandProcessor.process(
                    rawInput = prompt,
                    phoneState = latestPhoneState,
                    speakResponse = true,
                    mode = AutonomyMode.AUTO
                )
                ExecutionStore.complete(id, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Chat command error: ${e.message}")
                val error = CommandOutcome(
                    "Marcus could not confirm that request. Check command history before retrying; no success is assumed.",
                    CommandState.ERROR,
                    operatorProfile
                )
                ExecutionStore.complete(id, error)
            } finally {
                activeEntryId = null
                busy = false
            }
        }
    }

    fun executeSandbox(command: String) {
        if (busy) return
        if (!sandboxReady) {
            pendingSandboxCommand = null
            chatNotice = "Terminal: $sandboxStatusLabel. Provider setup changed or is unconfirmed; nothing was submitted."
            return
        }
        val id = ExecutionStore.begin(command, AutonomyMode.CODE, "Sandbox")
        activeEntryId = id
        busy = true
        chatNotice = ""
        scope.launch {
            try {
                ExecutionStore.event(
                    id,
                    "Confirmed external sandbox request",
                    "Requesting a fresh external VM. No execution or cleanup is assumed yet."
                )
                val result = commandProcessor.process(
                    rawInput = command,
                    phoneState = PhoneStateMonitor.collect(context),
                    speakResponse = false,
                    mode = AutonomyMode.CODE,
                    reviewConfirmed = true
                )
                ExecutionStore.complete(id, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Sandbox command error: ${e.message}")
                ExecutionStore.complete(
                    id,
                    CommandOutcome(
                        "The sandbox result could not be confirmed. Check the provider dashboard before retrying; no success or cleanup is assumed.",
                        CommandState.SANDBOX_FAILED,
                        operatorProfile
                    )
                )
            } finally {
                activeEntryId = null
                busy = false
            }
        }
    }

    fun submitCommand(raw: String, source: String = "Text") {
        val prompt = raw.trim()
        if (prompt.isBlank() || busy) return
        val sandboxPrefix = prompt.startsWith("sandbox:", ignoreCase = true)
        if (sandboxMode || sandboxPrefix) {
            val command = if (sandboxPrefix) prompt.substringAfter(':', "").trim() else prompt
            if (command.isBlank() || command.length > 20_000) {
                chatNotice = "Enter a terminal command between 1 and 20000 characters. Nothing was submitted."
                return
            }
            if (!sandboxReady) {
                chatNotice = "Terminal: $sandboxStatusLabel. Open Terminal to refresh provider setup; nothing was submitted."
                return
            }
            commandText = ""
            pendingSandboxCommand = command
            return
        }
        commandText = ""
        executeRequest(prompt.take(1000), source)
    }

    fun setSandboxMode(enabled: Boolean) {
        if (busy) return
        val generation = sandboxStatusGeneration + 1
        sandboxStatusGeneration = generation
        sandboxMode = enabled
        sandboxReady = false
        sandboxStatusLabel = if (enabled) "Checking setup / not connected" else "Setup required / not connected"
        pendingSandboxCommand = null
        commandText = ""
        chatNotice = ""
        if (!enabled) return
        chatNotice = "Checking sandbox provider setup. This is not a live execution or internet test."
        scope.launch {
            val check = try {
                val status = MarcusApiClient(config).sandboxStatus()
                val configured = status.optBoolean("configured", false)
                if (configured) {
                    SandboxCheck(
                        ready = true,
                        label = "Configured / live connection unverified",
                        notice = "${status.optString("provider", "sandbox")} provider is configured. This is setup state, not live reachability or isolation proof. Each confirmed run uses a fresh sandbox and returns a cleanup receipt."
                    )
                } else {
                    SandboxCheck(
                        ready = false,
                        label = "Setup required / not connected",
                        notice = "Terminal setup required / not connected: ${status.optString("status", "setup_required").replace('_', ' ')}. Configure the Brain provider and reopen Terminal; nothing can be submitted yet."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Sandbox status unavailable: ${e.message}")
                SandboxCheck(
                    ready = false,
                    label = "Status unavailable / not connected",
                    notice = "Sandbox provider status is unavailable and connection is unverified. No active connection or execution is assumed."
                )
            }
            if (sandboxMode && generation == sandboxStatusGeneration) {
                sandboxReady = check.ready
                sandboxStatusLabel = check.label
                chatNotice = check.notice
            }
        }
    }

    val runtimePermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        phoneState = PhoneStateMonitor.collect(context)
        pairingPaused = config.pairingPaused
        settingsStatus = "Permission state refreshed. Review Device access below."
        if (grants.containsKey(Manifest.permission.RECORD_AUDIO)) {
            chatNotice = if (grants[Manifest.permission.RECORD_AUDIO] == true) {
                "Microphone access granted. Tap Mic to speak."
            } else {
                "Microphone access was not granted. You can still type your request."
            }
        }
        MarcusLogStore.append("Updated runtime permissions")
    }

    val pairingJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) {
            settingsStatus = "JSON download cancelled. Pairing was not changed."
        } else {
            scope.launch {
                try {
                    val json = config.pairingJson()
                    withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openOutputStream(uri, "wt")
                            ?: throw IllegalStateException("Android could not open the selected file")
                        stream.use { output ->
                            output.write(json.toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                    }
                    settingsStatus = "Private JSON saved. Merge this phone’s entry into Vercel JARVIS_DEVICE_TOKENS, keep other phones, redeploy, then tap Pair now."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    settingsStatus = "JSON could not be saved: ${e.message}. Pairing was not changed."
                    MarcusLogStore.append("Pairing JSON export failed: ${e.message}")
                }
            }
        }
    }

    fun launchPairingJsonDownload() {
        if (busy) return
        settingsStatus = ""
        try {
            pairingJsonLauncher.launch(PairingIdentity.downloadName(config.deviceId))
        } catch (e: Exception) {
            settingsStatus = "JSON download could not open: ${e.message}. Pairing was not changed."
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                commandText = spoken.take(1000)
                MarcusLogStore.append("Voice heard: \"$spoken\"")
                submitCommand(spoken, "Voice")
            }
        }
    }

    fun launchVoice() {
        if (busy) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            chatNotice = "Allow microphone access to use voice input, or keep typing."
            runtimePermissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        chatNotice = ""
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, operatorProfile.language)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Marcus")
            }
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            chatNotice = "Voice input is unavailable on this device. Type your request instead."
            MarcusLogStore.append("Voice input unavailable: ${e.message}")
        }
    }

    fun resolveCommand(entry: WorkbenchEntry, approve: Boolean) {
        val currentOutcome = entry.outcome
        val commandId = currentOutcome?.commandId.orEmpty()
        if (commandId.isBlank() || busy) return
        if (!approve && currentOutcome?.state != CommandState.APPROVAL && currentOutcome?.state != CommandState.QUEUED) return
        if (approve && currentOutcome?.approvalReviewReady != true) {
            chatNotice = "Approval is disabled until the request and every reported action can be reviewed."
            return
        }
        activeEntryId = entry.id
        busy = true
        val action = if (approve) "Approval" else "Cancellation"
        ExecutionStore.event(
            entry.id,
            "$action requested",
            "Waiting for the authenticated Brain response; no outcome is assumed."
        )
        scope.launch {
            try {
                val client = MarcusApiClient(config)
                val response = if (approve) client.approveCommand(commandId) else client.cancelCommand(commandId)
                val outcome = commandActionOutcome(response, operatorProfile, approve)
                ExecutionStore.replaceOutcome(entry.id, outcome, "$action result")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("$action unconfirmed for $commandId: ${e.message}")
                ExecutionStore.event(
                    entry.id,
                    "$action not confirmed",
                    "Check command history before retrying. The previous receipt is preserved.",
                    CommandState.ERROR
                )
            } finally {
                activeEntryId = null
                busy = false
            }
        }
    }

    fun saveConnection(brainUrl: String, pairingToken: String) {
        if (busy) return
        val url = brainUrl.trim().trimEnd('/')
        val token = pairingToken.trim()
        if (url.isBlank() && token.isBlank()) {
            config.brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
            config.pairingToken = ""
            pairingPaused = config.pairingPaused
            settingsStatus = "Pairing removed from this phone. Recognized on-device commands remain available."
            return
        }
        if (url.isBlank() || token.isBlank()) {
            settingsStatus = "Enter both Brain URL and pairing token, or clear both to remove pairing."
            return
        }

        config.brainUrl = url
        config.pairingToken = token
        busy = true
        settingsStatus = "Checking this Device ID/token with the Brain; pairing is not confirmed yet."
        scope.launch {
            try {
                val latest = PhoneStateMonitor.collect(context)
                phoneState = latest
                MarcusApiClient(config).registerDevice(
                    PhoneStateMonitor.telemetryJson(latest),
                    PhoneStateMonitor.capabilitiesJson(latest),
                    operatorProfile
                )
                pairingPaused = config.pairingPaused
                settingsStatus = "Brain accepted this Device ID/token. Pairing is active; background bridge start is requested. Heartbeat acknowledgement is separate."
                MarcusLogStore.append("Registered with $url")
                try {
                    MarcusForegroundService.start(context)
                } catch (e: Exception) {
                    MarcusLogStore.append("Background bridge start failed after registration: ${e.message}")
                    settingsStatus = "Device registration was accepted, but the background bridge could not be started: ${e.message}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pairingPaused = config.pairingPaused
                settingsStatus = "Pairing not confirmed: ${e.message}"
                MarcusLogStore.append("Pair error: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    fun pairNow() {
        if (config.pairingToken.isBlank()) {
            settingsStatus = "Pairing token is missing. Restore it under Advanced / self-hosted."
            return
        }
        saveConnection(config.brainUrl, config.pairingToken)
    }

    fun toggleOverlay() {
        if (overlayRunning) {
            FloatingChatHeadService.stop(context)
            settingsStatus = "Marcus nudge stop requested."
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            settingsStatus = "Grant Display over other apps access, then return to enable the Marcus nudge."
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }.onFailure { settingsStatus = "Overlay settings are unavailable: ${it.message}" }
            return
        }
        val started = FloatingChatHeadService.start(context)
        settingsStatus = if (started) {
            "Marcus nudge foreground start requested."
        } else {
            "Marcus nudge could not be started. Check overlay permission and background restrictions."
        }
    }

    val pendingCommandApproval = entries.firstOrNull { it.id == pendingCommandApprovalId }

    Box(modifier = Modifier.fillMaxSize().background(MarcusColors.current.background)) {
        if (!settingsOpen) {
        MarcusChatScreen(
            entries = entries,
            commandText = commandText,
            onCommandTextChange = {
                commandText = it.take(if (sandboxMode) 20_000 else 1_000)
                chatNotice = ""
            },
            sandboxMode = sandboxMode,
            sandboxReady = sandboxReady,
            sandboxStatusLabel = sandboxStatusLabel,
            onSandboxModeChange = ::setSandboxMode,
            busy = busy,
            activeEntryId = activeEntryId,
            pairingPaused = pairingPaused,
            notice = chatNotice,
            onSubmit = { submitCommand(it) },
            onVoice = ::launchVoice,
            onOpenSettings = {
                settingsStatus = ""
                phoneState = PhoneStateMonitor.collect(context)
                pairingPaused = config.pairingPaused
                settingsOpen = true
            },
            onApprove = { entry ->
                if (entry.outcome?.approvalReviewReady == true) pendingCommandApprovalId = entry.id
                else chatNotice = "Approval is disabled until every reported action includes review details."
            },
            onCancel = { resolveCommand(it, false) },
            onReplay = { MarcusVoiceEngine.speak(context, it.message, operatorProfile.language) },
            onStopVoice = { MarcusVoiceEngine.stop(context) },
            modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()
        )
        }

        if (settingsOpen) {
            MarcusSettingsSheet(
                config = config,
                phoneState = phoneState,
                pairingPaused = pairingPaused,
                overlayRunning = overlayRunning,
                operatorProfile = operatorProfile,
                busy = busy,
                statusMessage = settingsStatus,
                themeMode = themeMode,
                onThemeModeChange = onThemeModeChange,
                onDismiss = { settingsOpen = false },
                onSaveConnection = ::saveConnection,
                onDownloadPairingJson = ::launchPairingJsonDownload,
                onPairNow = ::pairNow,
                onProfileChange = {
                    profileStore.profile = it
                    operatorProfile = profileStore.profile
                    settingsStatus = "Profile saved on this phone."
                },
                onVoiceFeedbackChange = { config.voiceFeedback = it },
                onLocalFirstChange = { config.localFirst = it },
                onToggleOverlay = ::toggleOverlay,
                onRequestPermissions = { runtimePermissionsLauncher.launch(it) },
                onStatus = { settingsStatus = it },
                onStopVoice = { MarcusVoiceEngine.stop(context) }
            )
        }

        pendingCommandApproval?.let { entry ->
            val outcome = entry.outcome
            if (outcome != null) {
                AlertDialog(
                    onDismissRequest = { if (!busy) pendingCommandApprovalId = null },
                    title = { Text("Review & approve") },
                    text = {
                        Text(
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                            text = buildString {
                                append("Request:\n")
                                append(entry.prompt)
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
                                append("\n\nApproval releases this command; execution is not confirmed until a receipt returns.")
                            },
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                pendingCommandApprovalId = null
                                resolveCommand(entry, true)
                            },
                            enabled = !busy && outcome.approvalReviewReady
                        ) {
                            Text("Approve & run")
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { pendingCommandApprovalId = null },
                            enabled = !busy
                        ) {
                            Text("Back")
                        }
                    }
                )
            }
        }

        pendingSandboxCommand?.let { command ->
            AlertDialog(
                onDismissRequest = { if (!busy) pendingSandboxCommand = null },
                title = { Text("Run in external sandbox?") },
                text = {
                    Text(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        text = buildString {
                            append("Command:\n")
                            append(command)
                            if (command.length > 4_000) append("\n\nScroll above to review the full ${command.length}-character command.")
                            append("\n\nThis requests a one-shot external Linux sandbox; it is not a persistent interactive session. ")
                            append("Guest files are temporary and do not persist between runs. ")
                            append("Network access is blocked by provider policy; live isolation and egress enforcement are not verified here. ")
                            append("Brain credentials are not forwarded. Maximum command time is 30 seconds. ")
                            append("A result is successful only with exit code 0 and confirmed cleanup.")
                        }
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingSandboxCommand = null
                            executeSandbox(command)
                        },
                            enabled = !busy && sandboxReady
                        ) {
                            Text("Run in sandbox")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingSandboxCommand = null }, enabled = !busy) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

internal fun commandActionOutcome(response: JSONObject, profile: OperatorProfile, approve: Boolean): CommandOutcome {
    val command = response.optJSONObject("command") ?: JSONObject()
    val status = command.optString("status", "not reported")
    val result = command.optString("result_message", "")
    val responseError = response.optString("error", "").trim()
    val failed = !response.optBoolean("ok", true) || responseError.isNotBlank() || status == "failed"
    val failureDetail = responseError.ifBlank { result }.ifBlank { "No success is assumed." }
    val state = when {
        failed -> CommandState.FAILED
        status == "awaiting_approval" -> CommandState.APPROVAL
        status == "queued" -> CommandState.QUEUED
        status == "completed" -> CommandState.COMPLETED
        status == "cancelled" -> CommandState.CANCELLED
        else -> CommandState.ERROR
    }
    val receipts = actionReceipts(
        command.optJSONArray("actions") ?: JSONArray(),
        includeReviewDetails = status == "awaiting_approval"
    )
    val receiptFailed = state == CommandState.COMPLETED && !successfulActionReceipts(receipts)
    val receiptCheckedState = if (receiptFailed) CommandState.FAILED else state
    val message = when {
        failed -> "Brain could not confirm the request. $failureDetail"
        receiptFailed -> "Brain reported completed, but action receipts are missing or not successful. No completion is assumed."
        approve && status == "queued" -> "Approval accepted. $result Execution is not confirmed until this phone acknowledges it."
        approve && status == "completed" -> "Brain reported completed after approval. $result"
        !approve && status == "cancelled" -> "Command cancelled. $result"
        state == CommandState.ERROR -> "Command status was not confirmed. No execution is assumed."
        else -> "Command status: $status. ${result.ifBlank { "No additional result was reported." }}"
    }
    return CommandOutcome(
        message = message,
        state = receiptCheckedState,
        profile = profile,
        commandId = command.optString("id", ""),
        actionReceipts = receipts,
        verification = verificationSummary(command.optJSONObject("verification"))
    )
}

private fun actionReceipts(
    json: JSONArray,
    includeReviewDetails: Boolean = false
): List<CommandActionReceipt> = (0 until json.length()).mapNotNull { index ->
    val action = json.optJSONObject(index) ?: return@mapNotNull null
    CommandActionReceipt(
        label = action.optString("label", action.optString("type", "Action")),
        type = action.optString("type", ""),
        status = action.optString("status", "not reported"),
        detail = action.optString("detail", action.optString("result_message", "")),
        source = action.optString("receiptSource", ""),
        reviewDetail = if (includeReviewDetails) action.toString(2) else ""
    )
}
