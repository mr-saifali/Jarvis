package com.jarvis.agent.service

import android.content.Context
import com.jarvis.agent.data.BrainCommand
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore

/**
 * One background heartbeat path shared by the foreground bridge and the
 * periodic WorkManager fallback: one cached phone snapshot feeds both
 * telemetry and capabilities, and every returned command is executed and
 * acknowledged with the same honest receipt.
 */
object BackgroundHeartbeat {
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
        for (cmd in commands) {
            log("Executing: ${cmd.prompt}")
            val (status, resultActions) = executor.executeActions(cmd.actions, config.voiceFeedback)
            val receipt = androidReceiptMessage(status, resultActions)
            log("Ack ${cmd.id}: $receipt")
            client.ackCommand(cmd.id, status, receipt, resultActions)
        }
        return commands
    }
}
