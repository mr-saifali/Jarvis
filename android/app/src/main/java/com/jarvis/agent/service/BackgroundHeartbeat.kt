package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.data.BrainCommand
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One background heartbeat path shared by the foreground bridge and the
 * periodic WorkManager fallback: one cached phone snapshot feeds both
 * telemetry and capabilities, and every returned command is executed and
 * acknowledged with the same honest receipt.
 *
 * [wake] lets the chat path trigger an immediate poll — no 15-second wait
 * between "bss abhi krta hu sir" and the phone actually doing the work.
 */
object BackgroundHeartbeat {
    private val wakeSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun wake() {
        wakeSignal.tryEmit(Unit)
    }

    suspend fun waitForWake(timeoutMs: Long) {
        if (timeoutMs <= 0L) return
        withTimeoutOrNull(timeoutMs) { wakeSignal.first() }
    }

    suspend fun runOnce(
        context: Context,
        config: MarcusConfig,
        client: MarcusApiClient,
        executor: DeviceActionExecutor,
        log: (String) -> Unit = { MarcusLogStore.append(it) }
    ): List<BrainCommand> {
        val state = PhoneStateMonitor.collectCached(context)
        val commands = client.sendHeartbeat(
            PhoneStateMonitor.telemetryJson(state),
            PhoneStateMonitor.capabilitiesJson(state),
            OperatorProfileStore(context).profile
        )
        ExecutionStore.init(context.applicationContext)
        runCatching { com.jarvis.agent.browser.BrowserTaskRunner.start(context) }
        runCatching { BackgroundAutopilot.tick(context, config, client) }
            .onFailure { log("Autopilot check skipped: ${it.message?.take(120)}") }
        for (cmd in commands) {
            log("Executing: ${cmd.prompt}")
            val (status, resultActions) = executor.executeActions(cmd.actions, speakResult = false, silent = false)
            val receipt = androidReceiptMessage(status, resultActions)
            log("Ack ${cmd.id}: $receipt")
            client.ackCommand(cmd.id, status, receipt, resultActions)
            // Chat bubble ka "abhi krta hu sir" abhi "Done boss" me badal jaye.
            val human = ExecutionStore.resolveCommandAck(cmd.id, status == "completed", resultActions)
            if (human != null && status != "completed" && config.voiceFeedback) {
                val operator = OperatorProfileStore(context).profile
                withContext(Dispatchers.Main) {
                    MarcusVoiceEngine.speak(context, human, operator.language)
                }
            }
        }
        return commands
    }
}
