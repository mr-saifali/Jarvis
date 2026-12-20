package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfile
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.data.PairingRequired
import com.jarvis.agent.data.verificationSummary
import com.jarvis.agent.persona.MarcusPersonaEngine
import com.jarvis.agent.persona.PersonaContext
import com.jarvis.agent.service.island.ContactResolver
import com.jarvis.agent.service.island.IntentRouter
import com.jarvis.agent.service.island.NotificationContextEngine
import com.jarvis.agent.personal.LocalAction
import com.jarvis.agent.personal.OfflineCommandParser
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class CommandState {
    LOCAL_ANSWER,
    LOCAL_EXECUTED,
    LOCAL_FAILED,
    BRAIN_ANSWER,
    QUEUED,
    APPROVAL,
    CANCELLED,
    COMPLETED,
    FAILED,
    SANDBOX_SUCCEEDED,
    SANDBOX_FAILED,
    ERROR
}

data class CommandActionReceipt(
    val label: String,
    val type: String,
    val status: String,
    val detail: String = "",
    val source: String = "",
    val reviewDetail: String = ""
) {
    val receiptStatusLabel: String
        get() {
            val normalized = status.trim().lowercase()
            return when (normalized) {
                "done", "completed" -> when (source) {
                    "android" -> "ANDROID ACCEPTED · NOT INDEPENDENTLY VERIFIED"
                    "brain" -> "BRAIN REPORTED DONE"
                    "sandbox" -> "EXTERNAL SANDBOX REPORTED EXIT 0"
                    else -> "DONE · SOURCE NOT REPORTED"
                }
                "queued" -> "QUEUED · EXECUTION NOT CONFIRMED"
                "awaiting_approval" -> "AWAITING APPROVAL · NOT EXECUTED"
                "approving" -> "APPROVAL IN PROGRESS"
                "executing" -> "EXECUTING REPORTED · EFFECTS NOT VERIFIED"
                "blocked" -> "BLOCKED · NOT EXECUTED"
                "failed", "error" -> "FAILED · INSPECT RECEIPT"
                "skipped" -> "SKIPPED · NOT EXECUTED"
                "cancelled" -> "CANCELLED · NOT EXECUTED"
                else -> "${normalized.ifBlank { "not reported" }.uppercase()} · SOURCE NOT REPORTED"
            }
        }
}

data class CommandOutcome(
    val message: String,
    val state: CommandState,
    val profile: OperatorProfile,
    val commandId: String = "",
    val actionReceipts: List<CommandActionReceipt> = emptyList(),
    val verification: String = "",
    val modelError: String = ""
) {
    val approvalReviewReady: Boolean
        get() = state == CommandState.APPROVAL && commandId.isNotBlank() &&
            actionReceipts.isNotEmpty() && actionReceipts.all { it.reviewDetail.isNotBlank() }

    val statusLabel: String
        get() = when (state) {
            CommandState.LOCAL_ANSWER -> "MARCUS · ON-PHONE ANSWER"
            CommandState.LOCAL_EXECUTED -> "ANDROID ACCEPTED LOCALLY"
            CommandState.LOCAL_FAILED -> "LOCAL ACTION NEEDS ATTENTION"
            CommandState.BRAIN_ANSWER -> if (modelError.isNotBlank()) {
                "BRAIN FALLBACK · MODEL UNAVAILABLE"
            } else {
                "BRAIN ANSWER"
            }
            CommandState.QUEUED -> "QUEUED · NOT YET VERIFIED"
            CommandState.APPROVAL -> "AWAITING YOUR APPROVAL"
            CommandState.CANCELLED -> "CANCELLED · NOT EXECUTED"
            CommandState.COMPLETED -> "BRAIN REPORTED COMPLETED"
            CommandState.FAILED -> "COMMAND FAILED"
            CommandState.SANDBOX_SUCCEEDED -> "SANDBOX EXIT 0 · CLEANUP CONFIRMED"
            CommandState.SANDBOX_FAILED -> "SANDBOX FAILED · INSPECT RECEIPT"
            CommandState.ERROR -> "NOT CONFIRMED"
        }
}

internal fun modelErrorDetail(response: JSONObject): String =
    cleanModelErrorDetail(response.optString("modelError", ""))

internal fun cleanModelErrorDetail(value: String?): String =
    value.orEmpty().trim().take(500)

enum class AutonomyMode(val label: String, val description: String, val requiresReview: Boolean) {
    AUTO("Auto", "Local-first when safe; existing cloud approvals stay unchanged.", false),
    ASK("Ask", "Nothing is submitted or changed until you review and confirm.", true),
    CODE("Sandbox", "Fresh external Linux VM; explicit confirmation and cleanup receipt required.", true),
    COMMS("Comms", "Review the request; sensitive steps still need explicit approval.", true),
    DEVICE("Device", "Recognized on-phone commands only; no cloud submission.", false)
}

/** Shared by Marcus chat, Quick Settings, floating pill and notification command bar. */
class MarcusCommandProcessor(context: Context) {
    private val appContext = context.applicationContext
    private val config = MarcusConfig(appContext)
    private val apiClient = MarcusApiClient(config)
    private val profiles = OperatorProfileStore(appContext)
    private val catalog = AbilityCatalog(appContext)
    private val executor = DeviceActionExecutor(appContext)
    private val contactResolver = ContactResolver(appContext)

    @Volatile
    private var pendingCallContacts: List<ContactResolver.ResolvedContact> = emptyList()

    suspend fun process(
        rawInput: String,
        phoneState: StarkPhoneState? = null,
        speakResponse: Boolean = true,
        mode: AutonomyMode = AutonomyMode.AUTO,
        reviewConfirmed: Boolean = false
    ): CommandOutcome {
        val input = rawInput.trim()
        val profile = profiles.profile
        val sandboxPrefix = input.startsWith("sandbox:", ignoreCase = true)
        val sandboxRequested = mode == AutonomyMode.CODE || sandboxPrefix
        val inputLimit = if (sandboxRequested) 20_000 else 1_000
        if (input.isEmpty() || input.length > inputLimit) {
            return finish(CommandOutcome("Enter a command between 1 and $inputLimit characters.", CommandState.ERROR, profile), speakResponse)
        }
        if (sandboxRequested && mode != AutonomyMode.CODE) {
            return CommandOutcome(
                "Terminal commands run only in Sandbox mode after your explicit confirmation. No provider request was made. Open Terminal mode in Marcus chat and review the command there.",
                CommandState.APPROVAL,
                profile
            )
        }
        if (mode == AutonomyMode.CODE) {
            if (!reviewConfirmed) {
                return CommandOutcome(
                    "Review this terminal command before anything is submitted. No sandbox was created and no command was run.",
                    CommandState.APPROVAL,
                    profile
                )
            }
            val command = if (sandboxPrefix) input.substringAfter(':', "").trim() else input
            return runSandbox(command, profile)
        }
        if (mode.requiresReview && !reviewConfirmed) {
            return CommandOutcome(
                "Review this request before anything is submitted or changed. No cloud request or device action has been made.",
                CommandState.APPROVAL,
                profile
            )
        }
        val state = phoneState ?: PhoneStateMonitor.collect(appContext)
        val counts = catalog.counts
        val personaContext = PersonaContext(
            operatorName = profile.name,
            callSign = profile.callSign,
            title = profile.title,
            hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            batteryPercent = state.batteryPercent,
            charging = state.charging,
            network = state.network,
            dnd = state.dnd,
            locked = state.locked,
            brightnessPercent = state.brightnessPercent,
            volumePercent = state.volumePercent,
            brainConfigured = config.brainUrl.isNotBlank() && config.pairingToken.isNotBlank(),
            accessibility = state.accessibility,
            notificationAccess = state.notificationAccess,
            dndAccess = state.dndAccess,
            brightnessAccess = state.brightnessAccess,
            camera = state.camera,
            abilityTotal = counts.total,
            abilityReady = counts.ready,
            abilityLimited = counts.limited,
            abilityApi = counts.api,
            abilitySetup = counts.setup,
            voiceAbilities = counts.voice
        )

        MarcusPersonaEngine.respond(input, personaContext)?.let { reply ->
            MarcusLogStore.append("Local persona: $reply")
            return finish(CommandOutcome(reply, CommandState.LOCAL_ANSWER, profile), speakResponse)
        }

        val prompt = MarcusPersonaEngine.stripWakeWord(input)
        val routed = IntentRouter.route(prompt)
        if (routed.route == IntentRouter.Route.WAKE_ONLY) {
            return finish(
                CommandOutcome(MarcusPersonaEngine.spokenLine(MarcusPersonaEngine.SpokenLine.HERE), CommandState.LOCAL_ANSWER, profile),
                speakResponse
            )
        }
        pendingCallChoice(prompt)?.let { contact ->
            return startCall(contact, profile, speakResponse)
        }
        when (routed.route) {
            IntentRouter.Route.CONTACT_CALL ->
                return handleContactCall(routed.contactQuery.orEmpty(), profile, speakResponse)
            IntentRouter.Route.NOTIFICATION_LAST ->
                return handleLastNotification(profile, speakResponse)
            IntentRouter.Route.NOTIFICATION_READ ->
                return handleReadNotifications(profile, speakResponse)
            IntentRouter.Route.NOTIFICATION_REPLY ->
                return handleNotificationReply(routed, profile, speakResponse)
            else -> Unit
        }
        val localActions = OfflineCommandParser.parse(prompt)
        if (localActions != null && (config.localFirst || config.pairingPaused || mode == AutonomyMode.DEVICE)) {
            return executeLocal(localActions, profile, speakResponse)
        }
        if (mode == AutonomyMode.DEVICE) {
            return finish(CommandOutcome(
                "Device mode only runs recognized on-phone commands. This request was not sent to the Brain and no device action was made.",
                CommandState.LOCAL_ANSWER,
                profile
            ), speakResponse)
        }
        return try {
            val response = apiClient.sendChatMessage(prompt, profile)
            val receipted = chatOutcome(response, profile)
            MarcusLogStore.append("Brain ${receipted.state}: ${receipted.message}")
            finish(receipted, speakResponse && !prompt.startsWith("say ", ignoreCase = true) && !prompt.startsWith("speak ", ignoreCase = true))
        } catch (_: PairingRequired) {
            finish(CommandOutcome(
                "The Brain link needs attention, ${profile.name}. Open Settings → Brain pairing, check the downloaded JSON and Vercel mapping, then tap Pair now. No cloud action was submitted; recognized on-device commands still work.",
                CommandState.ERROR,
                profile
            ), speakResponse)
        } catch (e: IllegalArgumentException) {
            finish(CommandOutcome(
                "${e.message ?: "Command not accepted"}. Nothing was queued.",
                CommandState.ERROR,
                profile
            ), speakResponse)
        } catch (e: Exception) {
            MarcusLogStore.append("Command submission unconfirmed: ${e.message}")
            finish(CommandOutcome(
                "I could not confirm submission, ${profile.name}. Check the connection and command history before retrying; I am not assuming the action ran.",
                CommandState.ERROR,
                profile
            ), speakResponse)
        }
    }

    /** Maps the session-chat envelope without turning queued work into a success receipt. */
    private fun chatOutcome(response: JSONObject, profile: OperatorProfile): CommandOutcome {
        val actionResult = response.optJSONObject("actionResult")
        val command = actionResult?.optJSONObject("command") ?: response.optJSONObject("command")
        val commandStatus = command?.optString("status", "").orEmpty()
        val actionStatus = actionResult?.optString("status", "").orEmpty()
        val status = commandStatus.ifBlank { actionStatus }
        val reply = response.optString("reply", "").trim()
        val actionSummary = actionResult?.optString("summary", "").orEmpty()
        val responseSummary = response.optString("summary", "")
        val summary = actionSummary.ifBlank { responseSummary }
        val resultMessage = command?.optString("result_message", "").orEmpty()
        val actionError = actionResult?.optString("error", "").orEmpty()
        val answer = reply.ifBlank {
            listOf(summary, resultMessage).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        }
        val outcome = when {
            !response.optBoolean("ok", true) || actionError.isNotBlank() || status == "failed" -> CommandOutcome(
                answer.ifBlank { actionError.ifBlank { "I could not confirm that request. No success is assumed." } },
                CommandState.FAILED,
                profile
            )
            status == "awaiting_approval" -> CommandOutcome(
                answer.ifBlank { "Understood, ${profile.name}. This action is waiting for your explicit approval. Nothing has been sent or changed yet." },
                CommandState.APPROVAL,
                profile
            )
            status == "queued" -> CommandOutcome(
                answer.ifBlank { "Command received, ${profile.name}. Execution is not confirmed until the handset acknowledges it." },
                CommandState.QUEUED,
                profile
            )
            status == "cancelled" -> CommandOutcome(
                answer.ifBlank { "Command cancelled. No execution is confirmed." },
                CommandState.CANCELLED,
                profile
            )
            status == "completed" -> CommandOutcome(
                answer.ifBlank { "Brain reported completed; inspect the receipts for details." },
                CommandState.COMPLETED,
                profile
            )
            answer.isNotBlank() -> CommandOutcome(answer, CommandState.BRAIN_ANSWER, profile)
            else -> CommandOutcome(
                "Marcus received the request but returned no answer. No action or completion is assumed.",
                CommandState.ERROR,
                profile
            )
        }
        val actionJson = command?.optJSONArray("actions")
            ?: actionResult?.optJSONArray("actions")
            ?: JSONArray()
        val receipts = (0 until actionJson.length()).mapNotNull { index ->
            val action = actionJson.optJSONObject(index) ?: return@mapNotNull null
            CommandActionReceipt(
                label = action.optString("label", action.optString("type", "Action")),
                type = action.optString("type", ""),
                status = action.optString("status", "not reported"),
                detail = action.optString("detail", action.optString("result_message", "")),
                source = action.optString("receiptSource", ""),
                reviewDetail = if (outcome.state == CommandState.APPROVAL) action.toString(2) else ""
            )
        }
        val receiptCheckedOutcome = if (outcome.state == CommandState.COMPLETED && !successfulActionReceipts(receipts)) {
            outcome.copy(
                message = "Brain reported completed, but action receipts are missing or not successful. No completion is assumed.",
                state = CommandState.FAILED
            )
        } else {
            outcome
        }
        return receiptCheckedOutcome.copy(
            commandId = command?.optString("id", "").orEmpty(),
            actionReceipts = receipts,
            verification = verificationSummary(
                command?.optJSONObject("verification")
                    ?: actionResult?.optJSONObject("verification")
                    ?: response.optJSONObject("verification")
            ),
            modelError = modelErrorDetail(response)
        )
    }

    private suspend fun runSandbox(command: String, profile: OperatorProfile): CommandOutcome {
        if (command.isEmpty() || command.length > 20_000) {
            return CommandOutcome(
                "Enter a terminal command between 1 and 20000 characters. No sandbox was created.",
                CommandState.SANDBOX_FAILED,
                profile
            )
        }
        return try {
            val response = apiClient.runSandboxTerminal(command)
            sandboxCommandOutcome(response, profile, command)
        } catch (_: PairingRequired) {
            CommandOutcome(
                "Brain pairing needs attention before a sandbox can be requested. Execution is not confirmed; open Settings → Connections and tap Pair now.",
                CommandState.SANDBOX_FAILED,
                profile
            )
        } catch (e: IllegalArgumentException) {
            CommandOutcome(
                "Sandbox request was not accepted: ${e.message ?: "invalid request"}. No success is assumed.",
                CommandState.SANDBOX_FAILED,
                profile
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MarcusLogStore.append("Sandbox result unconfirmed: ${e.message}")
            CommandOutcome(
                "The sandbox result could not be confirmed. The request may have reached the provider; check the provider dashboard before retrying. No success or cleanup is assumed.",
                CommandState.SANDBOX_FAILED,
                profile
            )
        }
    }

    /** Second-turn answer to "Which one shall I call?" clarification. */
    private fun pendingCallChoice(prompt: String): ContactResolver.ResolvedContact? {
        val pending = pendingCallContacts
        if (pending.isEmpty()) return null
        pendingCallContacts = emptyList()
        val lower = prompt.lowercase()
        return when {
            "second" in lower || "dusra" in lower -> pending.getOrNull(1)
            "first" in lower || "pehla" in lower -> pending.firstOrNull()
            else -> pending.firstOrNull { contact ->
                val name = contact.displayName.lowercase()
                val firstToken = name.substringBefore(' ')
                val promptTokens = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
                name in lower || firstToken in promptTokens
            }
        }
    }

    private suspend fun handleContactCall(
        query: String,
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        return when (val resolution = contactResolver.resolve(query)) {
            ContactResolver.Resolution.PermissionMissing -> finish(
                CommandOutcome(
                    "Contacts permission is needed to call $query, my lord. Open Marcus Settings → Island and grant Contacts access. No call was made.",
                    CommandState.ERROR, profile
                ), speakResponse
            )
            ContactResolver.Resolution.NotFound -> finish(
                CommandOutcome(
                    "I could not find a contact named $query, my lord. No call was made.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse
            )
            is ContactResolver.Resolution.Multiple -> {
                pendingCallContacts = resolution.contacts
                val names = resolution.contacts.joinToString(" and ") { it.displayName }
                finish(
                    CommandOutcome(
                        "I found $names, my lord. Which one shall I call?",
                        CommandState.LOCAL_ANSWER, profile
                    ), speakResponse
                )
            }
            is ContactResolver.Resolution.Found -> {
                contactResolver.learnAlias(query, resolution.contact.number)
                startCall(resolution.contact, profile, speakResponse)
            }
        }
    }

    private suspend fun startCall(
        contact: ContactResolver.ResolvedContact,
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        return when (val outcome = contactResolver.call(contact)) {
            ContactResolver.CallOutcome.DirectCallStarted -> finish(
                CommandOutcome(
                    MarcusPersonaEngine.callingLine(contact.displayName),
                    CommandState.LOCAL_EXECUTED, profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Call ${contact.displayName}",
                            type = "make_call",
                            status = "done",
                            detail = "Android accepted the call intent. Connection was not independently confirmed.",
                            source = "android"
                        )
                    )
                ), speakResponse
            )
            ContactResolver.CallOutcome.DialerOpened -> finish(
                CommandOutcome(
                    "Opening the dialer for ${contact.displayName}, my lord.",
                    CommandState.LOCAL_EXECUTED, profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Call ${contact.displayName}",
                            type = "make_call",
                            status = "done",
                            detail = "No CALL_PHONE permission, so the dialer was opened for the user to confirm.",
                            source = "android"
                        )
                    )
                ), speakResponse
            )
            is ContactResolver.CallOutcome.Failed -> finish(
                CommandOutcome(
                    outcome.reason,
                    CommandState.LOCAL_FAILED, profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Call ${contact.displayName}",
                            type = "make_call",
                            status = "failed",
                            detail = outcome.reason,
                            source = "android"
                        )
                    )
                ), speakResponse
            )
        }
    }

    private suspend fun handleLastNotification(
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        if (!config.notificationIntelligence) {
            return finish(
                CommandOutcome(
                    "Notification intelligence is off, my lord. Turn it on in Settings → Island.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse
            )
        }
        val latest = NotificationContextEngine.latest()
        val message = if (latest == null) {
            "No recent notification, my lord."
        } else {
            "That was — ${latest.spokenSummary()}."
        }
        return finish(CommandOutcome(message, CommandState.LOCAL_ANSWER, profile), speakResponse)
    }

    private suspend fun handleReadNotifications(
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        if (!config.notificationIntelligence) {
            return finish(
                CommandOutcome(
                    "Notification intelligence is off, my lord. Turn it on in Settings → Island.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse
            )
        }
        val recent = NotificationContextEngine.recent(3)
        val message = if (recent.isEmpty()) {
            "You have no recent notifications, my lord."
        } else {
            buildString {
                append("Here is what I found, my lord. ")
                recent.forEachIndexed { index, record ->
                    append("${index + 1}. ${record.spokenSummary()}. ")
                }
            }.trim()
        }
        return finish(CommandOutcome(message, CommandState.LOCAL_ANSWER, profile), speakResponse)
    }

    private suspend fun handleNotificationReply(
        routed: IntentRouter.Routed,
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        if (!config.notificationIntelligence) {
            return finish(
                CommandOutcome(
                    "Notification intelligence is off, my lord. Turn it on in Settings → Island.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse
            )
        }
        val replyText = routed.replyText.orEmpty()
        if (replyText.isBlank() || replyText.length > 1_000) {
            return finish(
                CommandOutcome(
                    "Say the reply after a colon, for example: Reply: I will reach in 20 minutes.",
                    CommandState.ERROR, profile
                ), speakResponse
            )
        }
        val target = NotificationContextEngine.findReplyTarget(routed.replyTargetHint)
            ?: return finish(
                CommandOutcome(
                    "No notification with a supported reply action, my lord. I did not send anything; open the app to reply there.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse
            )
        val targetName = target.title.ifBlank { target.appLabel }
        return when (MarcusNotificationService.replyToRecord(target, replyText)) {
            MarcusNotificationService.NotificationReplyResult.Sent -> finish(
                CommandOutcome(
                    "Reply sent to $targetName, my lord.",
                    CommandState.LOCAL_EXECUTED, profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Reply to $targetName",
                            type = "reply_notification",
                            status = "done",
                            detail = "The notification's RemoteInput action accepted the reply. Carrier/app delivery was not independently confirmed.",
                            source = "android"
                        )
                    )
                ), speakResponse
            )
            MarcusNotificationService.NotificationReplyResult.NoListener ->
                finish(CommandOutcome(
                    "Notification access is not connected, my lord. Grant it in Settings → Device access; no reply was sent.",
                    CommandState.ERROR, profile
                ), speakResponse)
            MarcusNotificationService.NotificationReplyResult.NoAction ->
                finish(CommandOutcome(
                    "That notification has no supported quick-reply action, my lord. I did not send anything.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse)
            MarcusNotificationService.NotificationReplyResult.Failed ->
                finish(CommandOutcome(
                    "The reply could not be sent, my lord. Nothing was delivered by Marcus.",
                    CommandState.LOCAL_FAILED, profile
                ), speakResponse)
        }
    }

    private suspend fun executeLocal(
        actions: List<LocalAction>,
        profile: OperatorProfile,
        speakResponse: Boolean
    ): CommandOutcome {
        val json = JSONArray()
        actions.forEach { item ->
            json.put(JSONObject().apply {
                put("type", item.type)
                put("label", item.label)
                put("requiresUnlock", item.requiresUnlock)
                put("stopOnFailure", item.stopOnFailure)
                item.parameters.forEach { (key, value) -> put(key, value) }
            })
        }
        val (status, results) = withContext(Dispatchers.IO) {
            executor.executeActions(json, speakResult = false, silent = true)
        }
        val accepted = (0 until results.length()).count { index -> results.optJSONObject(index)?.optString("status") == "done" }
        val failed = (0 until results.length()).mapNotNull { index ->
            val item = results.optJSONObject(index) ?: return@mapNotNull null
            if (item.optString("status") == "done") null else "${item.optString("label", item.optString("type"))} (${item.optString("status", "failed")})"
        }
        val succeeded = localExecutionSucceeded(
            status = status,
            expectedActions = actions.size,
            resultCount = results.length(),
            accepted = accepted,
            failedSteps = failed.size
        )
        val message = if (succeeded) {
            "Local sequence complete, ${profile.name}. Android accepted $accepted/${actions.size} step(s): ${actions.joinToString(" → ") { it.label }}. Effects that depend on another app still need visual confirmation."
        } else {
            "Local execution needs attention, ${profile.name}. Android accepted $accepted/${actions.size} step(s). ${failed.joinToString("; ").ifBlank { "One or more steps did not complete" }}. Check Settings → Device access; remaining workflow steps may have been skipped."
        }
        val receipts = (0 until results.length()).mapNotNull { index ->
            val action = results.optJSONObject(index) ?: return@mapNotNull null
            CommandActionReceipt(
                label = action.optString("label", action.optString("type", "Action")),
                type = action.optString("type", ""),
                status = action.optString("status", "not reported"),
                detail = action.optString("detail", ""),
                source = action.optString("receiptSource", "")
            )
        }
        MarcusLogStore.append("Local $status: $message")
        val explicitlySpoke = actions.any { it.type == "speak_tts" }
        return finish(
            CommandOutcome(
                message,
                if (succeeded) CommandState.LOCAL_EXECUTED else CommandState.LOCAL_FAILED,
                profile,
                actionReceipts = receipts
            ),
            speakResponse && !explicitlySpoke
        )
    }

    private suspend fun finish(outcome: CommandOutcome, speakResponse: Boolean): CommandOutcome {
        if (speakResponse && config.voiceFeedback) {
            withContext(Dispatchers.Main) {
                MarcusVoiceEngine.speak(appContext, outcome.message, outcome.profile.language)
            }
        }
        return outcome
    }
}

internal fun successfulActionReceipts(receipts: List<CommandActionReceipt>): Boolean =
    receipts.isNotEmpty() && receipts.all {
        it.status.trim().lowercase() in setOf("done", "completed")
    }

internal fun localExecutionSucceeded(
    status: String,
    expectedActions: Int,
    resultCount: Int,
    accepted: Int,
    failedSteps: Int
): Boolean = status == "completed" && expectedActions > 0 &&
    resultCount == expectedActions && accepted == expectedActions && failedSteps == 0

/** Maps only an explicit external-VM receipt; missing fields never become success. */
internal fun sandboxCommandOutcome(
    response: JSONObject,
    profile: OperatorProfile,
    command: String
): CommandOutcome {
    val exitCode = response.optInt("exitCode", Int.MIN_VALUE)
    val cleanup = response.optString("cleanup", "not reported").ifBlank { "not reported" }
    val reportedOk = response.optBoolean("ok", false)
    val cleanupConfirmed = cleanup == "destroyed" || cleanup == "already_absent"
    val ok = reportedOk && exitCode == 0 && cleanupConfirmed
    val stdout = response.optString("stdout", "").take(12_000)
    val stderr = response.optString("stderr", "").take(4_000)
    val duration = response.optLong("durationMs", -1L)
    val provider = response.optString("provider", "not reported").ifBlank { "not reported" }
    val error = response.optString("error", "").trim()
    val headline = when {
        ok -> "Ephemeral sandbox command completed with exit code 0."
        reportedOk -> "The sandbox returned an incomplete receipt. No success is assumed."
        error.isNotBlank() -> error
        else -> "Sandbox execution failed or could not be confirmed. No success is assumed."
    }
    val message = buildString {
        append(headline)
        append("\n\nProvider: ").append(provider)
        append("\nMode: ").append(response.optString("mode", "not reported"))
        append("\nExit code: ").append(if (exitCode == Int.MIN_VALUE) "not reported" else exitCode.toString())
        append("\nCleanup: ").append(cleanup)
        if (duration >= 0) append("\nDuration: ").append(duration).append(" ms")
        response.optString("errorKind", "").takeIf { it.isNotBlank() }?.let {
            append("\nError kind: ").append(it)
        }
        if (stdout.isNotBlank()) append("\n\nstdout:\n").append(stdout)
        if (stderr.isNotBlank()) append("\n\nstderr:\n").append(stderr)
        append("\n\nFresh VM per run; files do not persist between runs. Output is capped. Public internet is requested and private/metadata deny rules are configured; provider enforcement and live effects are not independently verified.")
    }
    val detail = "provider=$provider · exitCode=${if (exitCode == Int.MIN_VALUE) "not reported" else exitCode} · cleanup=$cleanup" +
        if (duration >= 0) " · duration=${duration}ms" else ""
    return CommandOutcome(
        message = message,
        state = if (ok) CommandState.SANDBOX_SUCCEEDED else CommandState.SANDBOX_FAILED,
        profile = profile,
        actionReceipts = listOf(
            CommandActionReceipt(
                label = "Terminal: ${command.take(120)}",
                type = "sandbox_terminal",
                status = if (ok) "done" else "failed",
                detail = detail,
                source = "sandbox"
            )
        )
    )
}
