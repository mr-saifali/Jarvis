package com.jarvis.agent

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.MarcusCommandProcessor
import com.jarvis.agent.service.MarcusForegroundService
import com.jarvis.agent.service.MarcusVoiceEngine
import com.jarvis.agent.service.PhoneStateMonitor
import com.jarvis.agent.service.StarkPhoneState
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Single owner of chat/settings state and command logic (v3 refactor).
 *
 * Before this, [MarcusApp] was a 700-line god-composable holding every state
 * variable inline. Now the composables only render [StateFlow]s and forward
 * events; all behaviour (submit, sandbox gating, approval, pairing, overlay)
 * lives here, framework-free apart from the Android APIs it already used.
 *
 * Activity-result launchers (voice, runtime permissions, file download) stay
 * in the composable layer because they need the Compose registry; their
 * results come back through [onVoiceResult], [onPermissionsResult] and
 * [exportPairingJson].
 */
class MarcusStateHolder(
    context: Context,
    val config: MarcusConfig
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        ExecutionStore.init(appContext)
    }
    private val commandProcessor = MarcusCommandProcessor(appContext)
    private val profileStore = OperatorProfileStore(appContext)

    val entries: StateFlow<List<WorkbenchEntry>> = ExecutionStore.entries

    private val _operatorProfile = MutableStateFlow(profileStore.profile)
    val operatorProfile: StateFlow<OperatorProfile> = _operatorProfile.asStateFlow()

    private val _commandText = MutableStateFlow("")
    val commandText: StateFlow<String> = _commandText.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _activeEntryId = MutableStateFlow<String?>(null)
    val activeEntryId: StateFlow<String?> = _activeEntryId.asStateFlow()

    private val _chatNotice = MutableStateFlow("")
    val chatNotice: StateFlow<String> = _chatNotice.asStateFlow()

    private val _settingsStatus = MutableStateFlow(SettingsStatus("", false))
    val settingsStatus: StateFlow<SettingsStatus> = _settingsStatus.asStateFlow()

    private val _phoneState = MutableStateFlow(PhoneStateMonitor.collect(appContext))
    val phoneState: StateFlow<StarkPhoneState> = _phoneState.asStateFlow()

    private val _pairingPaused = MutableStateFlow(config.pairingPaused)
    val pairingPaused: StateFlow<Boolean> = _pairingPaused.asStateFlow()

    private val _pendingApprovalId = MutableStateFlow<String?>(null)
    val pendingApprovalId: StateFlow<String?> = _pendingApprovalId.asStateFlow()

    private val _queuedPrompt = MutableStateFlow<String?>(null)
    val queuedPrompt: StateFlow<String?> = _queuedPrompt.asStateFlow()

    private val seenEntrances = mutableSetOf<String>()

    fun entranceSeen(key: String): Boolean = key in seenEntrances

    fun markEntranceSeen(key: String) {
        seenEntrances.add(key)
    }

    private var activeJob: Job? = null

    fun close() {
        scope.cancel()
    }

    fun refreshDeviceState() {
        _phoneState.value = PhoneStateMonitor.collect(appContext)
        _pairingPaused.value = config.pairingPaused
    }

    fun updateCommandText(text: String) {
        _commandText.value = text.take(4_000)
        _chatNotice.value = ""
    }

    fun setChatNotice(message: String) {
        _chatNotice.value = message
    }

    fun setSettingsStatus(message: String, isError: Boolean = false) {
        _settingsStatus.value = SettingsStatus(message, isError && message.isNotBlank())
    }

    fun stopVoice() {
        MarcusVoiceEngine.stop(appContext)
    }

    fun replay(outcome: CommandOutcome) {
        MarcusVoiceEngine.speak(appContext, outcome.message, _operatorProfile.value.language)
    }

    /** “New chat” — clears the session conversation. Never runs while a command is busy. */
    fun newChat() {
        if (_busy.value) return
        ExecutionStore.clear()
        _commandText.value = ""
        _queuedPrompt.value = null
        _chatNotice.value = ""
        _pendingApprovalId.value = null
    }

    fun submitCommand(raw: String, source: String = "Text") {
        val prompt = raw.trim().take(4_000)
        if (prompt.isBlank()) return
        if (_busy.value) {
            _queuedPrompt.value = prompt
            _commandText.value = ""
            _chatNotice.value = "Queued — it will send when the current reply finishes."
            return
        }
        _commandText.value = ""
        executeRequest(prompt, source)
    }

    fun cancelQueued() {
        if (_queuedPrompt.value != null) {
            _queuedPrompt.value = null
            _chatNotice.value = "Queued message removed."
        }
    }

    private fun drainQueue() {
        val next = _queuedPrompt.value ?: return
        _queuedPrompt.value = null
        _chatNotice.value = ""
        submitCommand(next, "Queued")
    }

    /**
     * Image turn: Brain describes the image first (vision route), then the
     * question + perceived content go through the normal command path so the
     * reply, receipts and retry all behave like a text turn. On any failure
     * nothing is sent and the composer keeps the user's text.
     */
    fun submitWithImage(text: String, imageBase64: String) {
        if (_busy.value || imageBase64.isBlank()) return
        val question = text.trim().take(4_000).ifBlank { "What is in this image?" }
        _busy.value = true
        _chatNotice.value = "Reading image…"
        var job: Job? = null
        job = scope.launch {
            try {
                val describePrompt = "The user asks: $question\n\n" +
                    "Extract all visible text exactly, name the app/screen, and list interactive elements."
                val response = MarcusApiClient(config).describeImage(imageBase64, describePrompt)
                val perceived = perceptionContextText(response)
                _busy.value = false
                _commandText.value = ""
                _chatNotice.value = ""
                val combined = "$question\n\n[Image perceived by Marcus]\n$perceived".take(4_000)
                executeRequest(combined, "Image")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MarcusLogStore.append("Image describe failed: ${e.message}")
                _chatNotice.value = "Image could not be read: ${e.message}. Your text is still in the composer."
            } finally {
                // Only clear busy if this describe job still owns the flight
                // (a successful handoff to executeRequest replaced activeJob).
                if (activeJob === job) {
                    activeJob = null
                    _busy.value = false
                }
            }
        }
        activeJob = job
    }

    private fun perceptionContextText(response: JSONObject): String {
        val state = response.optJSONObject("state")
        if (state == null) {
            val summary = response.optString("summary").trim()
            return summary.ifBlank { "(image received, but no readable content was reported)" }
        }
        val parts = mutableListOf<String>()
        val app = state.optString("app").trim()
        if (app.isNotBlank()) parts += "App/screen: $app"
        val visibleText = state.optString("text").trim()
        if (visibleText.isNotBlank()) parts += "Visible text:\n$visibleText"
        val elements = state.optJSONArray("elements")
        if (elements != null && elements.length() > 0) {
            val labels = mutableListOf<String>()
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val label = el.optString("label").trim()
                if (label.isNotBlank()) labels += label
            }
            if (labels.isNotEmpty()) parts += "Elements: ${labels.joinToString(", ")}"
        }
        if (state.optBoolean("locked", false)) parts += "Note: screen looks locked/blank/secure."
        return parts.joinToString("\n").take(2_500).ifBlank { "(no readable content reported)" }
    }

    fun onVoiceResult(spokenRaw: String) {
        val spoken = spokenRaw.trim()
        if (spoken.isEmpty()) return
        // Composer dictation fills the text for review; sending is the user's tap.
        // (Island/wake voice keeps its own auto-submit flow in the service.)
        _commandText.value = spoken.take(4_000)
        MarcusLogStore.append("Voice heard (composer draft): \"$spoken\"")
    }

    /** Edit the latest prompt: drops that turn (and anything newer), refills the composer. */
    fun editPrompt(entry: WorkbenchEntry) {
        if (_busy.value) return
        ExecutionStore.truncateFrom(entry.id)
        _commandText.value = entry.prompt.take(4_000)
        _queuedPrompt.value = null
        _pendingApprovalId.value = null
        _chatNotice.value = ""
    }

    private fun executeRequest(prompt: String, source: String = "Text") {
        if (_busy.value) return
        val id = ExecutionStore.begin(prompt, AutonomyMode.AUTO, source)
        val latestPhoneState = PhoneStateMonitor.collect(appContext)
        _phoneState.value = latestPhoneState
        _activeEntryId.value = id
        _busy.value = true
        _chatNotice.value = ""
        activeJob = scope.launch {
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
                    _operatorProfile.value
                )
                ExecutionStore.complete(id, error)
            } finally {
                activeJob = null
                _activeEntryId.value = null
                _busy.value = false
                drainQueue()
            }
        }
    }

    /**
     * Stop the in-flight command from the chat composer. Anything already
     * completed stays completed; the entry is closed as cancelled so the
     * timeline never implies success.
     */
    fun stopActiveCommand() {
        val job = activeJob ?: return
        if (!_busy.value) return
        val id = _activeEntryId.value
        job.cancel()
        MarcusVoiceEngine.stop(appContext)
        if (id != null) {
            ExecutionStore.complete(
                id,
                CommandOutcome(
                    "Stopped by you. Anything already completed stays completed; nothing further is assumed.",
                    CommandState.CANCELLED,
                    _operatorProfile.value
                )
            )
        }
    }

    fun requestApproval(entry: WorkbenchEntry) {
        if (entry.outcome?.approvalReviewReady == true) {
            _pendingApprovalId.value = entry.id
        } else {
            _chatNotice.value = "Approval is disabled until every reported action includes review details."
        }
    }

    fun dismissApproval() {
        if (!_busy.value) _pendingApprovalId.value = null
    }

    fun confirmApproval(entry: WorkbenchEntry) {
        _pendingApprovalId.value = null
        resolveCommand(entry, approve = true)
    }

    fun resolveCommand(entry: WorkbenchEntry, approve: Boolean) {
        val currentOutcome = entry.outcome
        val commandId = currentOutcome?.commandId.orEmpty()
        if (commandId.isBlank() || _busy.value) return
        if (!approve && currentOutcome?.state != CommandState.APPROVAL && currentOutcome?.state != CommandState.QUEUED) return
        if (approve && currentOutcome?.approvalReviewReady != true) {
            _chatNotice.value = "Approval is disabled until the request and every reported action can be reviewed."
            return
        }
        _activeEntryId.value = entry.id
        _busy.value = true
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
                val outcome = commandActionOutcome(response, _operatorProfile.value, approve)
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
                _activeEntryId.value = null
                _busy.value = false
                drainQueue()
            }
        }
    }

    fun onProfileChange(profile: OperatorProfile) {
        profileStore.profile = profile
        _operatorProfile.value = profileStore.profile
        _settingsStatus.value = SettingsStatus("Profile saved on this phone.", false)
    }

    fun onPermissionsResult(grants: Map<String, Boolean>) {
        refreshDeviceState()
        _settingsStatus.value = SettingsStatus("Permission state refreshed. Review Device access below.", false)
        if (grants.containsKey(Manifest.permission.RECORD_AUDIO)) {
            _chatNotice.value = if (grants[Manifest.permission.RECORD_AUDIO] == true) {
                "Microphone access granted. Tap the microphone button to speak."
            } else {
                "Microphone access was not granted. You can still type your request."
            }
        }
        MarcusLogStore.append("Updated runtime permissions")
    }

    fun exportPairingJson(contentResolver: ContentResolver, uri: Uri) {
        scope.launch {
            try {
                val json = config.pairingJson()
                withContext(Dispatchers.IO) {
                    val stream = contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalStateException("Android could not open the selected file")
                    stream.use { output ->
                        output.write(json.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                }
                _settingsStatus.value = SettingsStatus("Private JSON saved. Merge this phone\u2019s entry into JARVIS_DEVICE_TOKENS, keep other phones, redeploy, then tap Pair now.", false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _settingsStatus.value = SettingsStatus("JSON could not be saved: ${e.message}. Pairing was not changed.", true)
                MarcusLogStore.append("Pairing JSON export failed: ${e.message}")
            }
        }
    }

    fun saveConnection(brainUrl: String, pairingToken: String) {
        if (_busy.value) return
        val url = brainUrl.trim().trimEnd('/')
        val rawToken = pairingToken.trim()
        val pasted = com.jarvis.agent.data.PairingIdentity.resolvePastedToken(rawToken, config.deviceId)
        val token = pasted.token.orEmpty().trim()
        if (pasted.wasJson && token.isBlank()) {
            val other = pasted.jsonDeviceId
            _settingsStatus.value = SettingsStatus(
                if (other != null && other != config.deviceId) {
                    "That JSON belongs to a different Device ID ($other). This phone is ${config.deviceId} — tap Copy JSON here and use that object instead."
                } else {
                    "That JSON could not be read as {\"device-id\":\"token\"}. Copy JSON again and paste the whole object, including both braces."
                },
                true
            )
            return
        }
        if (pasted.wasJson && token.isNotBlank()) {
            MarcusLogStore.append("Parsed token from pasted JSON for Device ID ${config.deviceId}")
        }
        if (url.isBlank() && token.isBlank()) {
            config.brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
            config.pairingToken = ""
            _pairingPaused.value = config.pairingPaused
            _settingsStatus.value = SettingsStatus("Pairing removed from this phone. Recognized on-device commands remain available.", false)
            return
        }
        if (url.isBlank() || token.isBlank()) {
            _settingsStatus.value = SettingsStatus("Enter both Brain URL and pairing token, or clear both to remove pairing.", true)
            return
        }

        config.brainUrl = url
        config.pairingToken = token
        _busy.value = true
        _settingsStatus.value = SettingsStatus("Checking this Device ID/token with the Brain; pairing is not confirmed yet.", false)
        scope.launch {
            try {
                val latest = PhoneStateMonitor.collect(appContext)
                _phoneState.value = latest
                MarcusApiClient(config).registerDevice(
                    PhoneStateMonitor.telemetryJson(latest),
                    PhoneStateMonitor.capabilitiesJson(latest),
                    _operatorProfile.value
                )
                _pairingPaused.value = config.pairingPaused
                _settingsStatus.value = SettingsStatus("Paired ✓ Brain accepted this Device ID/token. Heartbeat acknowledgement is separate.", false)
                MarcusLogStore.append("Registered with $url")
                try {
                    MarcusForegroundService.start(appContext)
                } catch (e: Exception) {
                    MarcusLogStore.append("Background bridge start failed after registration: ${e.message}")
                    _settingsStatus.value = SettingsStatus("Device registration was accepted, but the background bridge could not be started: ${e.message}", true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pairingPaused.value = config.pairingPaused
                _settingsStatus.value = SettingsStatus("Pairing not confirmed: ${e.message}", true)
                MarcusLogStore.append("Pair error: ${e.message}")
            } finally {
                _busy.value = false
            }
        }
    }

    fun pairNow() {
        if (config.pairingToken.isBlank()) {
            _settingsStatus.value = SettingsStatus("Pairing token is missing. Restore it under Advanced / self-hosted.", true)
            return
        }
        saveConnection(config.brainUrl, config.pairingToken)
    }

    fun toggleOverlay() {
        if (FloatingChatHeadService.running.value) {
            FloatingChatHeadService.stop(appContext)
            config.islandEnabled = false
            _settingsStatus.value = SettingsStatus("Dynamic Island stopped.", false)
            return
        }
        if (!Settings.canDrawOverlays(appContext)) {
            _settingsStatus.value = SettingsStatus("Grant Display over other apps, then turn on Dynamic Island.", true)
            runCatching {
                appContext.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${appContext.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { _settingsStatus.value = SettingsStatus("Overlay settings are unavailable: ${it.message}", true) }
            return
        }
        val started = FloatingChatHeadService.start(appContext)
        config.islandEnabled = started
        _settingsStatus.value = if (started) {
            SettingsStatus("Marcus nudge foreground start requested.", false)
        } else {
            SettingsStatus("Marcus nudge could not be started. Check overlay permission and background restrictions.", true)
        }
    }
}

/** Settings status banner state: explicit severity, never inferred from wording. */
data class SettingsStatus(
    val message: String = "",
    val isError: Boolean = false
)
