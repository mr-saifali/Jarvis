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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.data.PairingCredentials
import com.jarvis.agent.data.PairingQr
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
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun MarcusApp(config: MarcusConfig, openConsole: Boolean = false) {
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
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var phoneState by remember { mutableStateOf(PhoneStateMonitor.collect(context)) }
    var pairingPaused by remember { mutableStateOf(config.pairingPaused) }
    var pendingPairing by remember { mutableStateOf<PairingCredentials?>(null) }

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

    fun submitCommand(raw: String, source: String = "Text") {
        val prompt = raw.trim()
        if (prompt.isBlank() || busy) return
        commandText = ""
        executeRequest(prompt.take(1000), source)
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

    val pairingScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw: String? = result.contents
        if (raw == null) {
            pendingPairing = null
            settingsStatus = "No QR was read. No pairing changes were saved."
        } else {
            try {
                val credentials = PairingQr.parse(raw)
                if (credentials.deviceId != config.deviceId) {
                    pendingPairing = null
                    settingsStatus = "This QR is for ${credentials.deviceId}, but this phone is ${config.deviceId}. Copy this phone’s Device ID and generate a fresh QR."
                } else {
                    settingsStatus = ""
                    pendingPairing = credentials
                }
            } catch (_: Exception) {
                pendingPairing = null
                settingsStatus = "That is not a valid Marcus pairing QR. Use the offline generator and try again; no pairing changes were saved."
            }
        }
    }

    fun launchPairingScanner() {
        if (busy) return
        settingsStatus = ""
        try {
            pairingScannerLauncher.launch(
                ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("Scan the private Marcus pairing QR")
                    setBeepEnabled(false)
                    setBarcodeImageEnabled(false)
                }
            )
        } catch (e: Exception) {
            settingsStatus = "The QR scanner could not open: ${e.message}. You can still pair manually below."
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
        val commandId = entry.outcome?.commandId.orEmpty()
        if (commandId.isBlank() || busy) return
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
            settingsStatus = "Brain pairing removed. Recognized on-device commands remain available."
            return
        }
        if (url.isBlank() || token.isBlank()) {
            settingsStatus = "Enter both Brain URL and pairing token, or clear both to remove pairing."
            return
        }

        config.brainUrl = url
        config.pairingToken = token
        busy = true
        settingsStatus = "Registering this phone; connection is not confirmed yet."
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
                settingsStatus = "Device registration accepted. Background bridge start is requested; heartbeat acknowledgement is separate."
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
                settingsStatus = "Connection not confirmed: ${e.message}"
                MarcusLogStore.append("Pair error: ${e.message}")
            } finally {
                busy = false
            }
        }
    }

    fun toggleOverlay() {
        if (overlayRunning) {
            FloatingChatHeadService.stop(context)
            settingsStatus = "Floating Marcus stop requested."
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            settingsStatus = "Grant Display over other apps access, then return to enable floating Marcus."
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
            "Floating Marcus foreground start requested."
        } else {
            "Floating Marcus could not be started. Check overlay permission and background restrictions."
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(HudColors.Carbon)) {
        MarcusChatScreen(
            entries = entries,
            commandText = commandText,
            onCommandTextChange = {
                commandText = it.take(1000)
                chatNotice = ""
            },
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
            onApprove = { resolveCommand(it, true) },
            onCancel = { resolveCommand(it, false) },
            onReplay = { MarcusVoiceEngine.speak(context, it.message, operatorProfile.language) },
            onStopVoice = { MarcusVoiceEngine.stop(context) },
            modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()
        )

        if (settingsOpen) {
            MarcusSettingsSheet(
                config = config,
                phoneState = phoneState,
                pairingPaused = pairingPaused,
                overlayRunning = overlayRunning,
                operatorProfile = operatorProfile,
                busy = busy,
                statusMessage = settingsStatus,
                onDismiss = { settingsOpen = false; pendingPairing = null },
                onSaveConnection = ::saveConnection,
                onScanPairingQr = ::launchPairingScanner,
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

        pendingPairing?.let { credentials ->
            AlertDialog(
                onDismissRequest = { if (!busy) pendingPairing = null },
                title = { Text("Confirm phone pairing") },
                text = {
                    Text(
                        "Brain URL\n${credentials.brainUrl}\n\nDevice ID\n${credentials.deviceId}\n\n" +
                            "Only continue if you generated this QR for this phone. Saving replaces the stored Brain URL and token, then requests authenticated registration; acceptance is reported separately."
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            pendingPairing = null
                            saveConnection(credentials.brainUrl, credentials.token)
                        },
                        enabled = !busy
                    ) { Text("Save & connect") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingPairing = null }, enabled = !busy) { Text("Cancel") }
                }
            )
        }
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
