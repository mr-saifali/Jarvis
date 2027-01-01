package com.jarvis.agent

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.MarcusThemeMode
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.PairingIdentity
import com.jarvis.agent.data.verificationSummary
import com.jarvis.agent.service.CommandActionReceipt
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.TinyAsrEngine
import com.jarvis.agent.service.successfulActionReceipts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Top-level destinations. Chat is home; Settings and Browser are full-screen pages. */
private enum class MarcusRoute { CHAT, SETTINGS, BROWSER, MULTISCREEN }

/**
 * App root (v3): owns navigation between Chat and Settings, the
 * activity-result launchers, and the two confirmation dialogs. All other
 * state and behaviour live in [MarcusStateHolder]; screens only render flows.
 */
@Composable
fun MarcusApp(
    config: MarcusConfig,
    openConsole: Boolean = false,
    themeMode: MarcusThemeMode = config.themeMode,
    onThemeModeChange: (MarcusThemeMode) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val stateHolder = remember { MarcusStateHolder(context.applicationContext, config) }

    DisposableEffect(lifecycleOwner, stateHolder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) stateHolder.refreshDeviceState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stateHolder.close()
        }
    }

    var routeName by rememberSaveable { mutableStateOf(MarcusRoute.CHAT.name) }
    var browserQuery by rememberSaveable { mutableStateOf("") }
    val route = MarcusRoute.values().firstOrNull { it.name == routeName } ?: MarcusRoute.CHAT

    // Spoken/typed "browser me ..." commands open the embedded browser.
    LaunchedEffect(Unit) {
        com.jarvis.agent.browser.JarvisBrowserBridge.request.collect { target ->
            if (target != null) {
                browserQuery = target
                routeName = MarcusRoute.BROWSER.name
                com.jarvis.agent.browser.JarvisBrowserBridge.consume()
            }
        }
    }

    // Voice/typed multi-screen commands from Marcus's expanded view open the workspace.
    LaunchedEffect(Unit) {
        com.jarvis.agent.browser.MultiScreenBridge.request.collect { command ->
            routeName = MarcusRoute.MULTISCREEN.name
        }
    }

    // The intent extra keeps its compatibility name; every launch now opens chat.
    LaunchedEffect(openConsole) {
        if (openConsole) routeName = MarcusRoute.CHAT.name
    }

    val entries by stateHolder.entries.collectAsState()
    val overlayRunning by FloatingChatHeadService.running.collectAsState()
    val operatorProfile by stateHolder.operatorProfile.collectAsState()
    val commandText by stateHolder.commandText.collectAsState()
    val busy by stateHolder.busy.collectAsState()
    val queuedPrompt by stateHolder.queuedPrompt.collectAsState()
    val activeEntryId by stateHolder.activeEntryId.collectAsState()
    val chatNotice by stateHolder.chatNotice.collectAsState()
    val settingsStatus by stateHolder.settingsStatus.collectAsState()
    val phoneState by stateHolder.phoneState.collectAsState()
    val pairingPaused by stateHolder.pairingPaused.collectAsState()
    val pendingApprovalId by stateHolder.pendingApprovalId.collectAsState()

    val runtimePermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        stateHolder.onPermissionsResult(grants)
    }

    val pairingJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) {
            stateHolder.setSettingsStatus("JSON download cancelled. Pairing was not changed.", false)
        } else {
            stateHolder.exportPairingJson(context.contentResolver, uri)
        }
    }

    fun launchPairingJsonDownload() {
        if (busy) return
        stateHolder.setSettingsStatus("")
        try {
            pairingJsonLauncher.launch(PairingIdentity.downloadName(config.deviceId))
        } catch (e: Exception) {
            stateHolder.setSettingsStatus("JSON download could not open: ${e.message}. Pairing was not changed.", true)
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                .orEmpty()
            stateHolder.onVoiceResult(spoken)
        }
    }

    val voiceScope = rememberCoroutineScope()

    fun launchVoice() {
        if (busy) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            stateHolder.setChatNotice("Allow microphone access to use voice input, or keep typing.")
            runtimePermissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }
        stateHolder.setChatNotice("")
        // Fast on-device TinyASR first (Hindi/Hinglish); system RecognizerIntent
        // stays as the fallback when the native lib or model download is missing.
        if (TinyAsrEngine.isNativeReady()) {
            if (!TinyAsrEngine.ensureModel(context)) {
                stateHolder.setChatNotice("TinyASR model not ready; using phone speech.")
            } else {
                stateHolder.setChatNotice("TinyASR sun raha hoon… bol ke ruk jao (max 12s)")
                voiceScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        TinyAsrEngine.recordAndTranscribe(context)
                    }
                    val spoken = result.getOrNull().orEmpty()
                    if (spoken.isNotBlank()) {
                        stateHolder.onVoiceResult(spoken)
                    } else {
                        stateHolder.setChatNotice(
                            "TinyASR ne kuch nahi suna (${result.exceptionOrNull()?.message ?: "retry karte hain"})."
                        )
                    }
                }
                return
            }
        }
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, operatorProfile.language)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Marcus")
            }
            voiceLauncher.launch(intent)
        } catch (e: Exception) {
            stateHolder.setChatNotice("Voice input is unavailable on this device. Type your request instead.")
            MarcusLogStore.append("Voice input unavailable: ${e.message}")
        }
    }

    val pendingApproval = entries.firstOrNull { it.id == pendingApprovalId }

    Box(modifier = Modifier.fillMaxSize().background(MarcusColors.current.background)) {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                val direction = if (targetState == MarcusRoute.CHAT) -1 else 1
                (slideInHorizontally(
                    animationSpec = tween(240),
                    initialOffsetX = { direction * it / 3 }
                ) + fadeIn(animationSpec = tween(240))) togetherWith
                    (slideOutHorizontally(
                        animationSpec = tween(240),
                        targetOffsetX = { -direction * it / 3 }
                    ) + fadeOut(animationSpec = tween(240)))
            },
            label = "marcus-route"
        ) { currentRoute ->
            when (currentRoute) {
                MarcusRoute.CHAT -> MarcusChatScreen(
                    entries = entries,
                    commandText = commandText,
                    onCommandTextChange = stateHolder::updateCommandText,
                    busy = busy,
                    activeEntryId = activeEntryId,
                    notice = chatNotice,
                    onSubmit = { stateHolder.submitCommand(it) },
                    onVoice = ::launchVoice,
                    onStopActive = stateHolder::stopActiveCommand,
                    onOpenBrowser = { query ->
                        browserQuery = query
                        routeName = MarcusRoute.BROWSER.name
                    },
                    onOpenSettings = {
                        stateHolder.setSettingsStatus("")
                        stateHolder.refreshDeviceState()
                        routeName = MarcusRoute.SETTINGS.name
                    },
                    onApprove = stateHolder::requestApproval,
                    onCancel = { stateHolder.resolveCommand(it, approve = false) },
                    onReplay = stateHolder::replay,
                    onStopVoice = stateHolder::stopVoice,
                    onDismissNotice = { stateHolder.setChatNotice("") },
                    queuedPrompt = queuedPrompt,
                    onCancelQueued = stateHolder::cancelQueued,
                    onSubmitImage = { text, image -> stateHolder.submitWithImage(text, image) },
                    onEditPrompt = stateHolder::editPrompt,
                    entranceSeen = { stateHolder.entranceSeen(it) },
                    markEntranceSeen = { stateHolder.markEntranceSeen(it) },
                    modifier = Modifier.fillMaxSize().marcusSafeInsetPadding()
                )
                MarcusRoute.BROWSER -> com.jarvis.agent.browser.JarvisBrowserScreen(
                    initialQuery = browserQuery,
                    onRequestMicPermission = { runtimePermissionsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO)) },
                    onClose = {
                        browserQuery = ""
                        routeName = MarcusRoute.CHAT.name
                    },
                    modifier = Modifier.fillMaxSize()
                )
                MarcusRoute.MULTISCREEN -> com.jarvis.agent.browser.MultiScreenWorkspace(
                    onClose = { routeName = MarcusRoute.CHAT.name },
                    modifier = Modifier.fillMaxSize()
                )
                MarcusRoute.SETTINGS -> MarcusSettingsSheet(
                    config = config,
                    phoneState = phoneState,
                    pairingPaused = pairingPaused,
                    overlayRunning = overlayRunning,
                    operatorProfile = operatorProfile,
                    busy = busy,
                    status = settingsStatus,
                    themeMode = themeMode,
                    onThemeModeChange = onThemeModeChange,
                    onDismiss = { routeName = MarcusRoute.CHAT.name },
                    onSaveConnection = stateHolder::saveConnection,
                    onDownloadPairingJson = ::launchPairingJsonDownload,
                    onPairNow = stateHolder::pairNow,
                    onProfileChange = stateHolder::onProfileChange,
                    onVoiceFeedbackChange = { config.voiceFeedback = it },
                    onLocalFirstChange = { config.localFirst = it },
                    onToggleOverlay = stateHolder::toggleOverlay,
                    onRequestPermissions = { runtimePermissionsLauncher.launch(it) },
                    onStatus = stateHolder::setSettingsStatus,
                    onStopVoice = stateHolder::stopVoice,
                    onNewChat = {
                        stateHolder.newChat()
                        routeName = MarcusRoute.CHAT.name
                    }
                )
            }
        }
    }

    pendingApproval?.let { entry ->
        val outcome = entry.outcome
        if (outcome != null) {
            ApprovalDialog(
                entry = entry,
                outcome = outcome,
                busy = busy,
                onDismiss = stateHolder::dismissApproval,
                onConfirm = { stateHolder.confirmApproval(entry) }
            )
        }
    }

}

@Composable
private fun ApprovalDialog(
    entry: WorkbenchEntry,
    outcome: CommandOutcome,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val palette = MarcusColors.current
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = RoundedCornerShape(24.dp),
        containerColor = palette.surface,
        title = {
            Text(
                "Review and approve",
                color = palette.text,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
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
                color = palette.secondaryText,
                fontSize = 14.sp,
                lineHeight = 21.sp
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !busy && outcome.approvalReviewReady,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent,
                    disabledContainerColor = palette.surfaceVariant,
                    disabledContentColor = palette.mutedText
                )
            ) {
                Text("Approve and run", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("Back", color = palette.text)
            }
        }
    )
}

internal fun commandActionOutcome(response: JSONObject, profile: OperatorProfile, approve: Boolean): CommandOutcome {
    val command = response.optJSONObject("command") ?: JSONObject()
    val status = command.optString("status", "not reported")
    val result = command.optString("result_message", "")
    val responseError = response.optString("error", "").trim()
    val failed = !response.optBoolean("ok", true) || responseError.isNotBlank() || status == "failed"
    val failureDetail = responseError.ifBlank { result }.ifBlank { "Abhi koi jawab nahi mila." }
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
        failed -> "${com.jarvis.agent.service.MarcusReplyStyle.next("fail")} $failureDetail"
        receiptFailed -> com.jarvis.agent.service.MarcusReplyStyle.failMessage(command.optJSONArray("actions") ?: JSONArray())
        approve && status == "queued" -> "${com.jarvis.agent.service.MarcusReplyStyle.next("start")} ${result.ifBlank { "abhi kar raha hu sir" }}"
        approve && status == "completed" -> com.jarvis.agent.service.MarcusReplyStyle.doneMessage(command.optJSONArray("actions") ?: JSONArray())
        !approve && status == "cancelled" -> "Cancel kar diya sir."
        state == CommandState.ERROR -> "Boss, abhi confirm nahi ho paya. Dobara bhej do na."
        else -> "${com.jarvis.agent.service.MarcusReplyStyle.next("start")} ${result.ifBlank { "phone par bhej diya" }}"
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
        label = com.jarvis.agent.service.MarcusReplyStyle.friendlyActionLabel(action),
        type = action.optString("type", ""),
        status = action.optString("status", "not reported"),
        detail = action.optString("detail", action.optString("result_message", "")),
        source = action.optString("receiptSource", ""),
        reviewDetail = if (includeReviewDetails) action.toString(2) else ""
    )
}
