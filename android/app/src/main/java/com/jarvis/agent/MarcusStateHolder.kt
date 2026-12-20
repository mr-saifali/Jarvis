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

    private val _settingsStatus = MutableStateFlow("")
    val settingsStatus: StateFlow<String> = _settingsStatus.asStateFlow()

    private val _phoneState = MutableStateFlow(PhoneStateMonitor.collect(appContext))
    val phoneState: StateFlow<StarkPhoneState> = _phoneState.asStateFlow()

    private val _pairingPaused = MutableStateFlow(config.pairingPaused)
    val pairingPaused: StateFlow<Boolean> = _pairingPaused.asStateFlow()

    private val _pendingApprovalId = MutableStateFlow<String?>(null)
    val pendingApprovalId: StateFlow<String?> = _pendingApprovalId.asStateFlow()

    private var activeJob: Job? = null

    fun close() {
        scope.cancel()
    }

    fun refreshDeviceState() {
        _phoneState.value = PhoneStateMonitor.collect(appContext)
        _pairingPaused.value = config.pairingPaused
    }

    fun updateCommandText(text: String) {
        _commandText.value = text.take(1_000)
        _chatNotice.value = ""
    }

    fun setChatNotice(message: String) {
        _chatNotice.value = message
    }

    fun setSettingsStatus(message: String) {
        _settingsStatus.value = message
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
        _chatNotice.value = ""
        _pendingApprovalId.value = null
    }

    fun submitCommand(raw: String, source: String = "Text") {
        val prompt = raw.trim()
        if (prompt.isBlank() || _busy.value) return
        _commandText.value = ""
        executeRequest(prompt.take(1_000), source)
    }

    fun onVoiceResult(spokenRaw: String) {
        val spoken = spokenRaw.trim()
        if (spoken.isEmpty()) return
        _commandText.value = spoken.take(1_000)
        MarcusLogStore.append("Voice heard: \"$spoken\"")
        submitCommand(spoken, "Voice")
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
            }
        }
    }

    fun onProfileChange(profile: OperatorProfile) {
        profileStore.profile = profile
        _operatorProfile.value = profileStore.profile
        _settingsStatus.value = "Profile saved on this phone."
    }

    fun onPermissionsResult(grants: Map<String, Boolean>) {
        refreshDeviceState()
        _settingsStatus.value = "Permission state refreshed. Review Device access below."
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
                _settingsStatus.value = "Private JSON saved. Merge this phone\u2019s entry into Vercel JARVIS_DEVICE_TOKENS, keep other phones, redeploy, then tap Pair now."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _settingsStatus.value = "JSON could not be saved: ${e.message}. Pairing was not changed."
                MarcusLogStore.append("Pairing JSON export failed: ${e.message}")
            }
        }
    }

    fun saveConnection(brainUrl: String, pairingToken: String) {
        if (_busy.value) return
        val url = brainUrl.trim().trimEnd('/')
        val token = pairingToken.trim()
        if (url.isBlank() && token.isBlank()) {
            config.brainUrl = MarcusConfig.DEFAULT_BRAIN_URL
            config.pairingToken = ""
            _pairingPaused.value = config.pairingPaused
            _settingsStatus.value = "Pairing removed from this phone. Recognized on-device commands remain available."
            return
        }
        if (url.isBlank() || token.isBlank()) {
            _settingsStatus.value = "Enter both Brain URL and pairing token, or clear both to remove pairing."
            return
        }

        config.brainUrl = url
        config.pairingToken = token
        _busy.value = true
        _settingsStatus.value = "Checking this Device ID/token with the Brain; pairing is not confirmed yet."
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
                _settingsStatus.value = "Brain accepted this Device ID/token. Pairing is active; background bridge start is requested. Heartbeat acknowledgement is separate."
                MarcusLogStore.append("Registered with $url")
                try {
                    MarcusForegroundService.start(appContext)
                } catch (e: Exception) {
                    MarcusLogStore.append("Background bridge start failed after registration: ${e.message}")
                    _settingsStatus.value = "Device registration was accepted, but the background bridge could not be started: ${e.message}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pairingPaused.value = config.pairingPaused
                _settingsStatus.value = "Pairing not confirmed: ${e.message}"
                MarcusLogStore.append("Pair error: ${e.message}")
            } finally {
                _busy.value = false
            }
        }
    }

    fun pairNow() {
        if (config.pairingToken.isBlank()) {
            _settingsStatus.value = "Pairing token is missing. Restore it under Advanced / self-hosted."
            return
        }
        saveConnection(config.brainUrl, config.pairingToken)
    }

    fun toggleOverlay() {
        if (FloatingChatHeadService.running.value) {
            FloatingChatHeadService.stop(appContext)
            _settingsStatus.value = "Dynamic Island stopped."
            return
        }
        if (!Settings.canDrawOverlays(appContext)) {
            _settingsStatus.value = "Grant Display over other apps, then turn on Dynamic Island."
            runCatching {
                appContext.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${appContext.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure { _settingsStatus.value = "Overlay settings are unavailable: ${it.message}" }
            return
        }
        val started = FloatingChatHeadService.start(appContext)
        _settingsStatus.value = if (started) {
            "Marcus nudge foreground start requested."
        } else {
            "Marcus nudge could not be started. Check overlay permission and background restrictions."
        }
    }
}
