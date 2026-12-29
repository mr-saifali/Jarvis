package com.jarvis.agent.agentic

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.jarvis.agent.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Heads-up "Allow / Stop" approvals for agent steps that send, pay, submit or
 * delete. Works while another app is on screen. No answer in 90s = not allowed.
 */
object AgentApprovals {
    const val CHANNEL = "marcus_agent"
    private const val ACTION = "com.jarvis.agent.AGENT_APPROVAL"
    private const val EXTRA_ID = "request_id"
    private const val EXTRA_ALLOW = "allow"
    const val PROGRESS_ID = 4710
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
    private val counter = AtomicInteger(5000)

    @Volatile
    var stopRequested: Boolean = false

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Marcus agent", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Live progress and approvals while Marcus works on your phone"
                }
            )
        }
    }

    private fun pi(context: Context, id: Int, allow: Boolean): PendingIntent {
        val intent = Intent(context, AgentApprovalReceiver::class.java)
            .setAction(ACTION)
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_ALLOW, allow)
        return PendingIntent.getBroadcast(
            context, id * 2 + if (allow) 1 else 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Suspends until the user taps Allow or Stop (or 90 seconds pass). */
    suspend fun ask(context: Context, title: String, detail: String): Boolean {
        ensureChannel(context)
        val id = counter.incrementAndGet()
        val deferred = CompletableDeferred<Boolean>()
        pending[id] = deferred
        val nm = context.getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.marcus_logo)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .addAction(0, "Allow", pi(context, id, true))
            .addAction(0, "Stop", pi(context, id, false))
            .build()
        runCatching { nm.notify(id, n) }
        val answer = withTimeoutOrNull(90_000) { deferred.await() } ?: false
        pending.remove(id)
        nm.cancel(id)
        return answer
    }

    internal fun answer(id: Int, allow: Boolean) {
        pending[id]?.complete(allow)
    }

    fun progress(context: Context, title: String, line: String) {
        ensureChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        val stopIntent = Intent(context, AgentApprovalReceiver::class.java).setAction(ACTION).putExtra(EXTRA_ID, -1)
        val stop = PendingIntent.getBroadcast(context, 4711, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.marcus_logo)
            .setContentTitle(title)
            .setContentText(line)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .addAction(0, "Stop agent", stop)
            .build()
        runCatching { nm.notify(PROGRESS_ID, n) }
    }

    fun clearProgress(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(PROGRESS_ID)
    }

    fun result(context: Context, title: String, body: String) {
        ensureChannel(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.marcus_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(com.jarvis.agent.notification.MarcusNotifications.openAppIntent(context))
            .build()
        runCatching { nm.notify(PROGRESS_ID + 1, n) }
    }
}

class AgentApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra("request_id", 0)
        if (id == -1) {
            AgentApprovals.stopRequested = true
            AgentApprovals.clearProgress(context)
            return
        }
        AgentApprovals.answer(id, intent.getBooleanExtra("allow", false))
    }
}
