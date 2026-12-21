package com.jarvis.agent.service

import android.app.Notification
import android.app.PendingIntent
import androidx.core.app.RemoteInput
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.jarvis.agent.ExecutionStore
import com.jarvis.agent.MainActivity
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.data.OperatorProfileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

class MarcusForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null

    companion object {
        private const val CHANNEL_ID = "jarvis_daemon_channel"
        private const val ASK = "com.jarvis.agent.ASK"
        private const val INPUT = "prompt"
        private const val NOTIF_ID = 101

        fun start(context: Context) {
            val intent = Intent(context, MarcusForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ExecutionStore.init(applicationContext)
        MarcusVoiceEngine.init(applicationContext)
        createNotificationChannel()
        startForeground(NOTIF_ID, commandNotification("Expand and tap Ask Marcus to give a command"))
    }

    private fun commandNotification(message: String): Notification {
        // Inline replies need a mutable PendingIntent; bind it to this non-exported service.
        val intent = Intent(this, MarcusForegroundService::class.java).setAction(ASK)
        val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pending = PendingIntent.getService(this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        val openIntent = Intent(this, MainActivity::class.java)
            .putExtra(MainActivity.OPEN_CONSOLE, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val openPending = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val action = NotificationCompat.Action.Builder(android.R.drawable.ic_btn_speak_now, "Ask Marcus", pending)
            .addRemoteInput(RemoteInput.Builder(INPUT).setLabel("Type a command").build())
            .setAuthenticationRequired(true).build()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.jarvis.agent.R.drawable.ic_stat_marcus)
            .setLargeIcon(com.jarvis.agent.notification.MarcusNotifications.appIconBitmap(this))
            .setColor(com.jarvis.agent.notification.MarcusNotifications.ACCENT)
            .setContentTitle("MARCUS command bar")
            .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET).setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPending)
            .setOngoing(true).addAction(action).build()
    }

    private fun status(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, commandNotification(message))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ASK) {
            val input = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT)?.toString()?.trim().orEmpty()
            val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
            when {
                locked -> status("Unlock your phone, then submit again.")
                input.length !in 1..1000 -> status("Enter a command between 1 and 1000 characters.")
                else -> scope.launch {
                    val id = ExecutionStore.begin(input, AutonomyMode.AUTO, "Notification")
                    try {
                        val outcome = MarcusCommandProcessor(applicationContext).process(input)
                        ExecutionStore.complete(id, outcome)
                        val review = if (outcome.state == CommandState.APPROVAL) {
                            " Open Marcus to review exact action details."
                        } else {
                            ""
                        }
                        status("${outcome.statusLabel}: ${outcome.message}$review".take(500))
                    } catch (e: CancellationException) {
                        ExecutionStore.event(id, "Request cancelled", "No result is assumed.")
                        throw e
                    } catch (_: Exception) {
                        ExecutionStore.event(id, "Request not confirmed", "Check command history before retrying.")
                        status("Could not confirm submission. Check connection and command history before retrying.")
                    }
                }
            }
        }
        if (pollJob?.isActive != true) {
            startPolling()
        }
        return START_STICKY
    }

    private fun startPolling() {
        val config = MarcusConfig(applicationContext)
        val client = MarcusApiClient(config)
        val executor = DeviceActionExecutor(applicationContext)

        pollJob = scope.launch {
            MarcusLogStore.append("Foreground bridge online -> ${config.brainUrl}")
            while (isActive) {
                if (config.pairingPaused) { delay(3_000L); continue }
                var sleepMs = 3_000L
                try {
                    val telemetry = collectTelemetry()
                    val caps = collectCapabilities()
                    val commands = client.sendHeartbeat(telemetry, caps, OperatorProfileStore(applicationContext).profile)
                    for (cmd in commands) {
                        MarcusLogStore.append("Executing: ${cmd.prompt}")
                        val (status, resultActions) = executor.executeActions(cmd.actions, config.voiceFeedback)
                        val receipt = androidReceiptMessage(status, resultActions)
                        MarcusLogStore.append("Ack ${cmd.id}: $receipt")
                        client.ackCommand(cmd.id, status, receipt, resultActions)
                    }
                } catch (_: com.jarvis.agent.data.PairingRequired) {
                    status("Pairing required. Update the Vercel JSON, redeploy, then open Marcus Settings and tap Pair now.")
                } catch (e: Exception) {
                    MarcusLogStore.append("Heartbeat error: ${e.message}")
                    sleepMs = 8_000L
                }
                delay(sleepMs)
            }
        }
    }

    private fun collectTelemetry(): JSONObject =
        PhoneStateMonitor.telemetryJson(applicationContext)

    private fun collectCapabilities(): JSONObject =
        PhoneStateMonitor.capabilitiesJson(applicationContext)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Marcus Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Silent background link for commands and updates"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
