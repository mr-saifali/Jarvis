package com.jarvis.agent.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.island.NotificationContextEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class MarcusNotificationService : NotificationListenerService() {

    enum class NotificationReplyResult { Sent, NoListener, NoAction, Failed }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile
        var instance: MarcusNotificationService? = null
            private set

        // Keep in step with NOISE_PACKAGES in brain/src/notification-filter.mjs.
        private val UNFORWARDED_PACKAGES = setOf("android", "com.android.systemui", "com.spotify.music", "com.spotify.lite")

        private val replyActions = ConcurrentHashMap<String, Notification.Action>()

        private val replyActionsByKey = ConcurrentHashMap<String, Notification.Action>()


        /**
         * Reply through the target notification's own RemoteInput action.
         * "Sent" means Android accepted the PendingIntent send; the receiving
         * app/carrier delivery is not independently confirmed.
         */
        fun replyToRecord(
            record: NotificationContextEngine.NotificationRecord,
            replyText: String
        ): NotificationReplyResult {
            val svc = instance ?: return NotificationReplyResult.NoListener
            val action = replyActionsByKey[record.key]
                ?: replyActions["${record.appLabel.lowercase()}::${record.title.lowercase()}"]
                ?: return NotificationReplyResult.NoAction
            val remoteInput = action.remoteInputs?.firstOrNull()
                ?: return NotificationReplyResult.NoAction
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            return try {
                action.actionIntent.send(svc, 0, intent)
                MarcusLogStore.append("Notification reply sent accepted for ${record.appLabel} (${record.title}); delivery was not confirmed")
                NotificationReplyResult.Sent
            } catch (e: Exception) {
                MarcusLogStore.append("Notification reply failed: ${e.message}")
                NotificationReplyResult.Failed
            }
        }

        fun isReady(): Boolean = instance != null

        fun sendQuickReply(app: String, sender: String, replyText: String): Boolean {
            val svc = instance ?: return false
            val key = "${app.lowercase()}::${sender.lowercase()}"
            val action = replyActions[key]
                ?: replyActions.entries.firstOrNull { it.key.startsWith("${app.lowercase()}::") }?.value
                ?: return false

            val remoteInput = action.remoteInputs?.firstOrNull() ?: return false
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            return try {
                action.actionIntent.send(svc, 0, intent)
                MarcusLogStore.append("RemoteInput reply intent sent to $app ($sender); delivery was not confirmed")
                true
            } catch (e: Exception) {
                MarcusLogStore.append("RemoteInput reply failed: ${e.message}")
                false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        MarcusLogStore.append("Notification Listener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val appLabel = friendlyAppName(sbn.packageName)
        val config = MarcusConfig(applicationContext)
        val sensitive = NotificationContextEngine.isSensitiveText(title) ||
            NotificationContextEngine.isSensitiveText(text)

        // Cache RemoteInput quick-reply action if present (by SBN key + legacy app/title key)
        val replyAction = sbn.notification?.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }
        if (replyAction != null) {
            replyActions["${appLabel.lowercase()}::${title.lowercase()}"] = replyAction
            replyActionsByKey[sbn.key] = replyAction
        }

        // Short-lived on-device context for "What was that?" / read / reply.
        // Sensitive notifications are redacted inside the engine and are
        // never forwarded to the Brain below.
        if (config.notificationIntelligence) {
            NotificationContextEngine.record(
                key = sbn.key,
                packageName = sbn.packageName,
                appLabel = appLabel,
                title = title,
                text = text,
                postedAtMillis = sbn.postTime,
                hasReplyAction = replyAction != null,
                allowedPackages = config.notificationAllowedPackages
            )
        }
        if (sensitive) {
            MarcusLogStore.append("Sensitive notification redacted; not stored or forwarded")
            return
        }

        // System and Spotify status noise stays on the phone.
        if (config.pairingPaused || sbn.packageName in UNFORWARDED_PACKAGES) return
        val client = MarcusApiClient(config)
        scope.launch {
            try {
                client.postNotification(appLabel, title, text, sbn.packageName)
                MarcusLogStore.append("Forwarded notification [$appLabel] $title")
            } catch (_: com.jarvis.agent.data.PairingRequired) {
                // The shared pairing gate pauses forwarding until explicit re-registration.
            } catch (e: Exception) {
                MarcusLogStore.append("Notification forward error: ${e.message}")
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        val key = sbn?.key ?: return
        NotificationContextEngine.remove(key)
        replyActionsByKey.remove(key)
    }

    private fun friendlyAppName(pkg: String): String = when {
        pkg.contains("whatsapp", ignoreCase = true) -> "WhatsApp"
        pkg.contains("gm", ignoreCase = true) || pkg.contains("mail", ignoreCase = true) -> "Gmail"
        pkg.contains("spotify", ignoreCase = true) -> "Spotify"
        pkg.contains("messaging", ignoreCase = true) || pkg.contains("mms", ignoreCase = true) -> "SMS"
        // "com.linkedin.android" is LinkedIn, not the "android" system package.
        else -> pkg.removeSuffix(".android").substringAfterLast('.')
    }
}
