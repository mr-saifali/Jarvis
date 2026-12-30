package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.abilities.AbilityCatalog
import com.jarvis.agent.browser.ArenaBackgroundBridge
import com.jarvis.agent.browser.ArenaCommandParser
import com.jarvis.agent.browser.JarvisBrowserBridge
import com.jarvis.agent.browser.JarvisBrowserResolver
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

/** True when the model failure is a temporary provider rate/quota limit. */
internal fun modelErrorIsRateLimited(value: String?): Boolean {
    val text = value.orEmpty().trimStart()
    return text.startsWith("[RATE_LIMITED]") ||
        text.startsWith("[QUOTA_EXCEEDED]") ||
        text.startsWith("[PROVIDER_UNAVAILABLE]") ||
        text.startsWith("[PROVIDER_TIMEOUT]") ||
        (text.contains("_LIMIT]") && !text.startsWith("[REMOTE_LLM_DISABLED]"))
}

/** Calm, non-alarming heading for the model-fallback card. */
internal fun modelErrorTitle(value: String?): String = when {
    !modelErrorIsRateLimited(value) -> "Model se baat nahi hui"
    value.orEmpty().trimStart().startsWith("[PROVIDER_TIMEOUT]") -> "Model slow raha"
    value.orEmpty().trimStart().startsWith("[PROVIDER_UNAVAILABLE]") -> "Model abhi busy hai"
    value.orEmpty().trimStart().startsWith("[QUOTA_EXCEEDED]") -> "Aaj ka quota khatam"
    value.orEmpty().contains("_DAY_LIMIT]") -> "Aaj ki limit khatam"
    value.orEmpty().contains("_MONTH_LIMIT]") -> "Mahine ki limit khatam"
    value.orEmpty().contains("_LIMIT]") -> "Request limit se badi hai"
    else -> "Thodi der rukna padega"
}

/** User-facing explanation; the raw provider detail stays available separately. */
internal fun modelErrorFriendlyDetail(value: String?): String = when {
    !modelErrorIsRateLimited(value) -> cleanModelErrorDetail(value)
    value.orEmpty().trimStart().startsWith("[PROVIDER_TIMEOUT]") -> "Jawab late aaya, isliye chhod diya. Phir bol dijiye."
    value.orEmpty().trimStart().startsWith("[PROVIDER_UNAVAILABLE]") -> "Model busy hai. Ek minute baad try kijiye."
    value.orEmpty().trimStart().startsWith("[QUOTA_EXCEEDED]") -> "Aaj ka free quota khatam. Kal reset hoga — abhi bar-bar bhejne se kuch nahi hoga."
    value.orEmpty().contains("_DAY_LIMIT]") || value.orEmpty().contains("_MONTH_LIMIT]") ->
        "Ye MARCUS ki apni limit hai, provider ka error nahi. Reset ka time upar likha hai."
    value.orEmpty().contains("_LIMIT]") -> "Ye request limit se badi hai, bheji nahi gayi."
    else -> "Thodi der ke liye rate limit hai. Ek minute baad bol dijiye."
}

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
        // No manual terminal mode: code execution happens only when the Brain
        // plans the run_sandbox_command tool action and the user approves it.
        if (input.isEmpty() || input.length > 1_000) {
            return finish(CommandOutcome("Enter a command between 1 and 1000 characters.", CommandState.ERROR, profile), speakResponse)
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
        val clock = Calendar.getInstance()
        val personaContext = PersonaContext(
            operatorName = profile.name,
            callSign = profile.callSign,
            title = profile.title,
            hour = clock.get(Calendar.HOUR_OF_DAY),
            minute = clock.get(Calendar.MINUTE),
            // Calendar.SUNDAY is 1 → PersonaContext uses 0 = Sunday … 6 = Saturday.
            weekday = clock.get(Calendar.DAY_OF_WEEK) - 1,
            dayOfMonth = clock.get(Calendar.DAY_OF_MONTH),
            month = clock.get(Calendar.MONTH) + 1,
            year = clock.get(Calendar.YEAR),
            timeZone = clock.timeZone.id,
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
        val arenaPrompt = ArenaCommandParser.submitPrompt(prompt)
        if (arenaPrompt != null) {
            ArenaBackgroundBridge.enqueue(appContext, arenaPrompt)
            return finish(
                CommandOutcome(
                    "Arena ko background me bhej diya, ${profile.name}: '${arenaPrompt.take(160)}'. " +
                        "Tum phone par apna kaam kar sakte ho; baad me 'Arena ka status btao' bolke jawab check karna.",
                    CommandState.LOCAL_EXECUTED,
                    profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Arena background bridge",
                            type = "arena_submit",
                            status = "done",
                            detail = arenaPrompt.take(300),
                            source = "android"
                        )
                    )
                ),
                speakResponse
            )
        }
        if (ArenaCommandParser.isStatusQuery(prompt)) {
            val status = withContext(Dispatchers.Main) { ArenaBackgroundBridge.status(appContext) }
            return finish(CommandOutcome(status.chatSummary(), CommandState.LOCAL_ANSWER, profile), speakResponse)
        }

        // Solo founder / developer command center — deterministic, works offline.
        val founder = com.jarvis.agent.agentic.FounderDesk
        val focus = com.jarvis.agent.agentic.FocusMode
        val focusMinutes = focus.startMinutes(prompt)
        if (focusMinutes != null || focus.looksLikeStop(prompt) || focus.looksLikeStatus(prompt)) {
            val text = withContext(Dispatchers.IO) {
                when {
                    focus.looksLikeStop(prompt) -> focus.end(appContext)
                    focus.looksLikeStatus(prompt) -> focus.status(appContext)
                    else -> focus.start(appContext, focusMinutes ?: 45)
                }
            }
            return finish(CommandOutcome(text, CommandState.LOCAL_EXECUTED, profile), speakResponse)
        }
        val founderText = when {
            founder.looksLikeCapture(prompt) -> founder.capture(appContext, prompt)
            founder.looksLikeBoard(prompt) -> founder.board(appContext)
            founder.looksLikeWrap(prompt) -> founder.wrap(appContext)
            founder.looksLikeDone(prompt) -> founder.done(appContext, prompt)
            else -> null
        }
        if (founderText != null) {
            return finish(CommandOutcome(founderText, CommandState.LOCAL_EXECUTED, profile), speakResponse)
        }

        val goalMatch = Regex("""^(?:agent goal|persistent goal|long goal)\s*[:\-]?\s*(.+)$""", RegexOption.IGNORE_CASE).matchEntire(prompt)
        val resumeGoal = Regex("""^(?:goal resume karo|goal continue karo|resume goal)$""", RegexOption.IGNORE_CASE).matches(prompt)
        val listGoals = Regex("""^(?:goals? (?:status|list|dikhao)|active goals?)$""", RegexOption.IGNORE_CASE).matches(prompt)
        val pauseGoal = Regex("""^(?:goal pause karo|pause goal|goal rok do)$""", RegexOption.IGNORE_CASE).matches(prompt)
        if (goalMatch != null || resumeGoal || listGoals || pauseGoal) {
            val text = withContext(Dispatchers.IO) {
                when {
                    pauseGoal -> com.jarvis.agent.agentic.AgentRuns.pause(appContext, apiClient)
                    listGoals -> com.jarvis.agent.agentic.AgentRuns.status(appContext, apiClient)
                    resumeGoal -> {
                        val saved = com.jarvis.agent.agentic.AgentRuns.activeId(appContext)
                        if (saved.isNullOrBlank()) "Resume karne ke liye koi saved goal nahi hai. 'agent goal: ...' se naya banao."
                        else com.jarvis.agent.agentic.AgentRuns.drive(appContext, apiClient, "", profile.language, saved)
                    }
                    else -> com.jarvis.agent.agentic.AgentRuns.drive(
                        appContext, apiClient,
                        goalMatch?.groupValues?.get(1).orEmpty(),
                        profile.language,
                        null
                    )
                }
            }
            return finish(CommandOutcome(text, CommandState.BRAIN_ANSWER, profile), speakResponse)
        }

        val browserTarget = if (JarvisBrowserResolver.isBackgroundBrowserCommand(prompt)) null
        else JarvisBrowserResolver.browserCommand(prompt)
        if (browserTarget != null) {
            val url = JarvisBrowserResolver.resolve(browserTarget)
            JarvisBrowserBridge.open(browserTarget)
            val label = if (browserTarget.isBlank()) "Google start page" else browserTarget
            return finish(
                CommandOutcome(
                    "Opening Jarvis personal browser here on this phone, ${profile.name}: $label. " +
                        "Check the page before trusting what loads.",
                    CommandState.LOCAL_EXECUTED,
                    profile,
                    actionReceipts = listOf(
                        CommandActionReceipt(
                            label = "Jarvis personal browser",
                            type = "browser_open",
                            status = "done",
                            detail = url,
                            source = "android"
                        )
                    )
                ),
                speakResponse
            )
        }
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
        run {
            com.jarvis.agent.agentic.AgenticCommands(appContext).handle(prompt, profile.language)?.let { reply ->
                MarcusLogStore.append("Agentic: ${reply.text.take(160)}")
                return finish(
                    CommandOutcome(reply.text, if (reply.ok) CommandState.LOCAL_EXECUTED else CommandState.LOCAL_FAILED, profile),
                    speakResponse
                )
            }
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
        if (com.jarvis.agent.agentic.HarnessAgent.enabled(appContext) && !config.pairingPaused) {
            try {
                val h = com.jarvis.agent.agentic.HarnessAgent.run(appContext, prompt, profile.language)
                if (!h.notConfigured) {
                    MarcusLogStore.append("Harness: ${h.text.take(160)}")
                    return finish(
                        CommandOutcome(h.text, if (h.ok) CommandState.BRAIN_ANSWER else CommandState.FAILED, profile),
                        speakResponse
                    )
                }
                MarcusLogStore.append("Harness not configured on Brain; using classic chat")
            } catch (_: PairingRequired) {
                // fall through to the classic path, which explains pairing
            } catch (e: Exception) {
                MarcusLogStore.append("Harness unavailable (${e.message?.take(100)}); using classic chat")
            }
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
        val failureReason = response.optString("reason", "").ifBlank {
            actionResult?.optString("reason", "").orEmpty()
        }.trim()
        val failureFix = response.optString("fix", "").ifBlank {
            actionResult?.optString("fix", "").orEmpty()
        }.trim()
        val agentStatus = response.optString("agentStatus", "").ifBlank {
            actionResult?.optString("agentStatus", "").orEmpty()
        }.trim()
        val agentReason = response.optString("agentReason", "").ifBlank {
            actionResult?.optString("agentReason", "").orEmpty()
        }.trim()
        val answer = reply.ifBlank {
            listOf(summary, resultMessage).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        }
        val isFailure = !response.optBoolean("ok", true) || actionError.isNotBlank() || status == "failed"
        val explainedAnswer = if (failureReason.isNotBlank() && isFailure) {
            listOf(failureReason, failureFix).filter { it.isNotBlank() }.joinToString(". ").let {
                if (answer.isNotBlank() && !answer.contains(failureReason)) "$it\n$answer" else it
            }
        } else {
            answer
        }
        val outcome = when {
            isFailure -> CommandOutcome(
                explainedAnswer.ifBlank { actionError.ifBlank { "Ye nahi ho paya; koi action confirm nahi hua." } },
                CommandState.FAILED,
                profile
            )
            status == "awaiting_approval" -> CommandOutcome(
                answer.ifBlank { "Iske liye aapki approval chahiye, ${profile.name}." },
                CommandState.APPROVAL,
                profile
            )
            status == "queued" -> CommandOutcome(
                answer.ifBlank { "Command bhej diya, ${profile.name}. Phone ka jawab aate hi batata hoon." },
                CommandState.QUEUED,
                profile
            )
            status == "cancelled" -> CommandOutcome(
                answer.ifBlank { "Cancel kar diya." },
                CommandState.CANCELLED,
                profile
            )
            status == "completed" -> CommandOutcome(
                answer.ifBlank { "Ho gaya, ${profile.name}." },
                CommandState.COMPLETED,
                profile
            )
            answer.isNotBlank() -> CommandOutcome(answer, CommandState.BRAIN_ANSWER, profile)
            else -> CommandOutcome(
                "Brain se khaali jawab aaya. Kuch nahi hua.",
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
        val withAgentLine = if (agentStatus.isNotBlank() && !isFailure && !outcome.message.contains("Agent:")) {
            val line = when (agentStatus) {
                "model" -> "Agent: model plan."
                "deterministic" -> "Agent: known command, deterministic path."
                "fallback" -> "Agent: deterministic fallback (${agentReason.ifBlank { "model plan unavailable" }})."
                else -> ""
            }
            if (line.isBlank()) outcome else outcome.copy(message = "${outcome.message}\n$line".trim())
        } else outcome
        val receiptCheckedOutcome = if (withAgentLine.state == CommandState.COMPLETED && !successfulActionReceipts(receipts)) {
            withAgentLine.copy(
                message = "Ho gaya lagta hai, par phone se receipt nahi mili — pakka nahi.",
                state = CommandState.FAILED
            )
        } else {
            withAgentLine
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
