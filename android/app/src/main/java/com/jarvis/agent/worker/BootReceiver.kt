package com.jarvis.agent.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.service.FloatingChatHeadService
import com.jarvis.agent.service.MarcusForegroundService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            MarcusForegroundService.start(context)
            MarcusHeartbeatWorker.schedule(context)
            // Restore the island exactly as it was left (dot + wake listening).
            val config = MarcusConfig(context.applicationContext)
            if (config.islandEnabled && Settings.canDrawOverlays(context)) {
                FloatingChatHeadService.start(context)
                if (config.islandWakeListening && !config.globalMicMuted) {
                    FloatingChatHeadService.setWakeListening(context, true)
                }
            }
        }
    }
}
