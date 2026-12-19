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
import com.jarvis.agent.personal.LocalAction
import com.jarvis.agent.personal.OfflineCommandParser
import java.util.Calendar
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
    ERROR
}

data class CommandActionReceipt(
    val label: String,
    val type: String,
    val status: String,
    val detail: String = "",
    val source: String = ""
) {
    val receiptStatusLabel: String
        get() {
            val normalized = status.trim().lowercase()
            return when (normalized) {
                "done", "completed" -> when (source) {
                    "android" -> "ANDROID ACCEPTED · NOT INDEPENDENTLY VERIFIED"
                    "brain" -> "BRAIN REPORTED DONE"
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
    val verification: String = ""
) {
    val statusLabel: String
        get() = when (state) {
            CommandState.LOCAL_ANSWER -> "MARCUS · ON-PHONE ANSWER"
            CommandState.LOCAL_EXECUTED -> "ANDROID ACCEPTED LOCALLY"
            CommandState.LOCAL_FAILED -> "LOCAL ACTION NEEDS ATTENTION"
            CommandState.BRAIN_ANSWER -> "BRAIN ANSWER"
            CommandState.QUEUED -> "QUEUED · NOT YET VERIFIED"
            CommandState.APPROVAL -> "AWAITING YOUR APPROVAL"
            CommandState.CANCELLED -> "CANCELLED · NOT EXECUTED"
            CommandState.COMPLETED -> "BRAIN REPORTED COMPLETED"
            CommandState.FAILED -> "COMMAND FAILED"
            CommandState.ERROR -> "NOT CONFIRMED"
        }
}

enum class AutonomyMode(val label: String, val description: String, val requiresReview: Boolean) {
    AUTO("Auto", "Local-first when safe; existing cloud approvals stay unchanged.", false),
    ASK("Ask", "Nothing is submitted or changed until you review and confirm.", true),
    CODE("Code", "Opens the existing explicit skill runner; no code runs on submit.", true),
    COMMS("Comms", "Review the request; sensitive steps still need explicit approval.", true),
    DEVICE("Device", "Recognized on-phone commands only; no cloud submission.", false)
}

/** Shared by the console, Quick Settings, floating pill and notification command bar. */
class MarcusCommandProcessor(context: Context) {
    private val appContext = context.applicationContext
    private val config = MarcusConfig(appContext)
    private val profiles = OperatorProfileStore(appContext)
    private val catalog = AbilityCatalog(appContext)
    private val executor = DeviceActionExecutor(appContext)

    suspend fun process(
        rawInput: String,
        phoneState: StarkPhoneState? = null,
        speakResponse: Boolean = true,
        mode: AutonomyMode = AutonomyMode.AUTO,
        reviewConfirmed: Boolean = false
    ): CommandOutcome {
        val input = rawInput.trim()
        val profile = profiles.profile
        if (input.isEmpty() || input.length > 1000) {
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
        if (prompt.isEmpty()) {
            return finish(CommandOutcome("Say a command after “Marcus”, for example: Marcus, status report.", CommandState.ERROR, profile), speakResponse)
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
        if (mode == AutonomyMode.CODE) {
            return finish(CommandOutcome(
                "Code mode uses the explicit skill runner in Headquarters. No code was submitted by the console.",
                CommandState.LOCAL_ANSWER,
                profile
            ), speakResponse)
        }

        return try {
            val response = MarcusApiClient(config).sendCommand(prompt, profile)
            val command = response.optJSONObject("command")
            val status = command?.optString("status", "")?.ifBlank { response.optString("status", "") }.orEmpty()
            val summary = response.optString("summary", "Command submitted").ifBlank { "Command submitted" }
            val resultMessage = command?.optString("result_message", "").orEmpty()
            val kind = response.optString("kind", "")
            val outcome = when {
                status == "awaiting_approval" -> CommandOutcome(
                    "Understood, ${profile.name}. This action is waiting for your explicit approval. Nothing has been sent or changed yet.",
                    CommandState.APPROVAL,
                    profile
                )
                status == "queued" -> CommandOutcome(
                    "Command received, ${profile.name}. ${resultMessage.ifBlank { "The steps are queued for this phone" }}. Execution is not confirmed until the handset acknowledges it.",
                    CommandState.QUEUED,
                    profile
                )
                status == "cancelled" -> CommandOutcome(
                    resultMessage.ifBlank { "Command cancelled. No execution is confirmed." },
                    CommandState.CANCELLED,
                    profile
                )
                !response.optBoolean("ok", true) || status == "failed" -> CommandOutcome(
                    "I could not complete that request, ${profile.name}. ${response.optString("error", "").ifBlank { resultMessage.ifBlank { summary } }}",
                    CommandState.FAILED,
                    profile
                )
                status == "completed" -> CommandOutcome(
                    listOf(summary, resultMessage).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    CommandState.COMPLETED,
                    profile
                )
                kind == "persona" || kind == "skill" || kind == "briefing" || kind == "routine" ->
                    CommandOutcome(summary, CommandState.BRAIN_ANSWER, profile)
                else -> CommandOutcome(
                    listOf(summary, resultMessage).filter { it.isNotBlank() }.distinct().joinToString(" · "),
                    CommandState.BRAIN_ANSWER,
                    profile
                )
            }
            val actionJson = command?.optJSONArray("actions") ?: JSONArray()
            val receipts = (0 until actionJson.length()).mapNotNull { index ->
                val action = actionJson.optJSONObject(index) ?: return@mapNotNull null
                CommandActionReceipt(
                    label = action.optString("label", action.optString("type", "Action")),
                    type = action.optString("type", ""),
                    status = action.optString("status", "not reported"),
                    detail = action.optString("detail", action.optString("result_message", "")),
                    source = action.optString("receiptSource", "")
                )
            }
            val receipted = outcome.copy(
                commandId = command?.optString("id", "").orEmpty(),
                actionReceipts = receipts,
                verification = verificationSummary(command?.optJSONObject("verification") ?: response.optJSONObject("verification"))
            )
            MarcusLogStore.append("Brain ${receipted.state}: ${receipted.message}")
            finish(receipted, speakResponse && !prompt.startsWith("say ", ignoreCase = true) && !prompt.startsWith("speak ", ignoreCase = true))
        } catch (_: PairingRequired) {
            finish(CommandOutcome(
                "The Brain link needs attention, ${profile.name}. Open Setup and check the URL and device token. No cloud action was submitted; local diagnostics and the ability guide still work.",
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
        val message = if (status == "completed" && failed.isEmpty()) {
            "Local sequence complete, ${profile.name}. Android accepted $accepted/${actions.size} step(s): ${actions.joinToString(" → ") { it.label }}. Effects that depend on another app still need visual confirmation."
        } else {
            "Local execution needs attention, ${profile.name}. Android accepted $accepted/${actions.size} step(s). ${failed.joinToString("; ").ifBlank { "One or more steps did not complete" }}. Check Setup permissions; remaining workflow steps may have been skipped."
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
                if (status == "completed") CommandState.LOCAL_EXECUTED else CommandState.LOCAL_FAILED,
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
