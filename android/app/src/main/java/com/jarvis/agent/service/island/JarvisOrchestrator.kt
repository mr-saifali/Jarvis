package com.jarvis.agent.service.island

import android.content.Context
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.persona.MarcusPersonaEngine
import com.jarvis.agent.service.AutonomyMode
import com.jarvis.agent.service.CommandOutcome
import com.jarvis.agent.service.CommandState
import com.jarvis.agent.service.MarcusCommandProcessor
import com.jarvis.agent.service.StarkPhoneState

/**
 * Island-facing entry point for voice/text commands (Project Marcus 2.0, Part 8).
 *
 * Routing architecture (existing classes keep their jobs, nothing is duplicated):
 * - [IntentRouter] classifies deterministic local intents inside
 *   [MarcusCommandProcessor] (contact calls, notification read/reply).
 * - `OfflineCommandParser` + `DeviceActionExecutor` run recognized on-phone
 *   commands locally — simple operations never touch the cloud.
 * - `MarcusApiClient` (the Brain/Arena reasoning provider) is used only by the
 *   processor when a request actually needs reasoning or an approved action.
 * - This orchestrator adds island policy on top: global mute gating and the
 *   wake-word greeting, then delegates to the processor exactly once.
 */
class JarvisOrchestrator(context: Context) {

    private val appContext = context.applicationContext
    private val config = MarcusConfig(appContext)
    private val processor = MarcusCommandProcessor(appContext)

    fun wakeGreeting(): String = MarcusPersonaEngine.spokenLine(MarcusPersonaEngine.SpokenLine.HERE)

    suspend fun handle(
        rawInput: String,
        phoneState: StarkPhoneState? = null,
        speakResponse: Boolean = true,
        voiceInitiated: Boolean = false,
        mode: AutonomyMode = AutonomyMode.AUTO
    ): CommandOutcome {
        if (voiceInitiated && config.globalMicMuted) {
            val profile = OperatorProfileStore(appContext).profile
            return CommandOutcome(
                "Voice is muted, my lord. Turn off Global mute in Settings → Island.",
                CommandState.LOCAL_FAILED,
                profile
            )
        }
        return processor.process(
            rawInput = rawInput,
            phoneState = phoneState,
            speakResponse = speakResponse,
            mode = mode
        )
    }
}
