package com.jarvis.agent.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.OperatorProfileStore
import com.jarvis.agent.service.DeviceActionExecutor
import com.jarvis.agent.service.PhoneStateMonitor
import java.util.concurrent.TimeUnit

class MarcusHeartbeatWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            val config = MarcusConfig(applicationContext)
            if (config.pairingPaused) return Result.success()
            val client = MarcusApiClient(config)
            val executor = DeviceActionExecutor(applicationContext)
            val commands = client.sendHeartbeat(
                PhoneStateMonitor.telemetryJson(applicationContext),
                PhoneStateMonitor.capabilitiesJson(applicationContext),
                OperatorProfileStore(applicationContext).profile
            )
            for (cmd in commands) {
                val (status, resultActions) = executor.executeActions(cmd.actions)
                val detail = if (status == "completed") cmd.ackMessage else "Android status: $status"
                client.ackCommand(cmd.id, status, detail, resultActions)
            }
            Result.success()
        } catch (_: com.jarvis.agent.data.PairingRequired) {
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<MarcusHeartbeatWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "jarvis_periodic_heartbeat",
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
