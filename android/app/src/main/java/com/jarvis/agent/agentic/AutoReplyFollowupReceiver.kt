package com.jarvis.agent.agentic

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.jarvis.agent.service.MarcusNotificationService

/** Founder's own "Haan / Nahi / likha hua jawab" on the confirmation notification. */
class AutoReplyFollowupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("pending_id") ?: return
        val pending = PendingReplyStore.get(context, id) ?: return
        PendingReplyStore.remove(context, id)
        if (intent.getBooleanExtra("skip", false)) {
            com.jarvis.agent.service.AutopilotLog.record(
                context, "notifications",
                "${pending.sender} ke liye follow-up aapne rok diya", false
            )
            return
        }
        val answer = runCatching { RemoteInput.getResultsFromIntent(intent)?.getCharSequence("reply_text")?.toString() }
            .getOrNull().orEmpty()
        MarcusNotificationService.sendPendingFollowup(context, id, answer)
    }
}
