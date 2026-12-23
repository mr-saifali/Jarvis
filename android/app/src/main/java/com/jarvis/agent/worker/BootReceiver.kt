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
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        val config = MarcusConfig(appContext)
        // Don't leave a permanent foreground service running with no pairing.
        if (!config.pairingPaused) MarcusForegroundService.start(appContext)
        MarcusHeartbeatWorker.schedule(appContext)
        // Restore the island exactly as it was left (dot + wake listening).
        if (config.islandEnabled && Settings.canDrawOverlays(appContext)) {
            FloatingChatHeadService.start(appContext)
            if (config.islandWakeListening && !config.globalMicMuted) {
                FloatingChatHeadService.setWakeListening(appContext, true)
            }
        }
    }
}
