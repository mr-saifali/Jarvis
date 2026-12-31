package com.jarvis.agent.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.jarvis.agent.R
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import com.jarvis.agent.data.MarcusLogStore
import com.jarvis.agent.service.island.NotificationContextEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
        private const val MAX_CACHED_REPLY_ACTIONS = 64

        private val replyActions = ConcurrentHashMap<String, Notification.Action>()
        private val replyActionsByKey = ConcurrentHashMap<String, Notification.Action>()
        private val pendingActions = ConcurrentHashMap<String, Notification.Action>()

        /** Founder answer → his own words sent back on his behalf. Never invents facts. */
        fun sendPendingFollowup(context: android.content.Context, id: String, answer: String) {
            val pending = com.jarvis.agent.agentic.PendingReplyStore.get(context, id) ?: return
            com.jarvis.agent.agentic.PendingReplyStore.remove(context, id)
            val action = pendingActions.remove(id) ?: return
            val reply = com.jarvis.agent.agentic.AutoReplyBrain.followUpReply(
                answer, com.jarvis.agent.agentic.OnDeviceMemory.addressFor(context, pending.sender)
            ) ?: return
            val svc = instance ?: return
            val sent = sendRemoteInput(svc, action, reply, "${pending.app} (${pending.sender}) founder reply")
            AutopilotLog.record(
                context, "notifications",
                if (sent) "${pending.sender} (${appLabelOf(pending.app)}) ko aapke jawab ka reply bheja (delivery confirm nahi)"
                else "${pending.sender} ko follow-up bhejna nahi ho paya",
                false
            )
        }

        private fun appLabelOf(pkg: String): String = pkg.substringAfterLast('.')

        private fun cacheReplyAction(key: String, legacyKey: String, action: Notification.Action) {
            if (replyActions.size >= MAX_CACHED_REPLY_ACTIONS || replyActionsByKey.size >= MAX_CACHED_REPLY_ACTIONS) {
                replyActions.clear()
                replyActionsByKey.clear()
            }
            replyActions[legacyKey] = action
            replyActionsByKey[key] = action
        }

        /** Android accepted the PendingIntent send; app/carrier delivery is not confirmed. */
        private fun sendRemoteInput(
            svc: MarcusNotificationService,
            action: Notification.Action,
            replyText: String,
            label: String
        ): Boolean {
            val remoteInput = action.remoteInputs?.firstOrNull() ?: return false
            val intent = Intent()
            val bundle = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
            android.app.RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
            return try {
                action.actionIntent.send(svc, 0, intent)
                MarcusLogStore.append("Notification reply intent sent to $label; delivery was not confirmed")
                true
            } catch (e: Exception) {
                MarcusLogStore.append("Notification reply failed: ${e.message}")
                false
            }
        }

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
            val label = "${record.appLabel} (${record.title})"
            return if (sendRemoteInput(svc, action, replyText, label)) {
                NotificationReplyResult.Sent
            } else {
                NotificationReplyResult.Failed
            }
        }

        fun isReady(): Boolean = instance != null

        fun sendQuickReply(app: String, sender: String, replyText: String): Boolean {
            val svc = instance ?: return false
            val prefix = "${app.lowercase()}::"
            val action = replyActions["$prefix${sender.lowercase()}"]
                ?: replyActions.entries.firstOrNull { it.key.startsWith(prefix) }?.value
                ?: return false
            return sendRemoteInput(svc, action, replyText, "$app ($sender)")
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
        val replyAction = sbn.notification?.actions?.firstOrNull { it.remoteInputs?.isNotEmpty() == true }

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
        // Background Autopilot: "todo: ..." / "followup: ..." wale notifications
        // seedha founder board me save, bina kisi bahar ke message bheje.
        if (!sensitive) {
            runCatching {
                com.jarvis.agent.service.BackgroundAutopilot.autoCaptureNotification(
                    applicationContext, appLabel, title, text, sbn.key
                )
            }
        }

        // Kharcha tracker (opt-in): keeps only amount + merchant + time, never the text.
        runCatching { com.jarvis.agent.agentic.ExpenseTracker.record(applicationContext, title, text) }

        if (!sensitive) handleAutoReplyFlow(sbn, extras, appLabel, title, text, replyAction)

        if (sensitive) {
            MarcusLogStore.append("Sensitive notification redacted; not stored or forwarded")
            return
        }

        // Cache RemoteInput quick-reply action if present (by SBN key + legacy app/title key).
        // Sensitive notification titles never reach this cache.
        if (replyAction != null) {
            cacheReplyAction(sbn.key, "${appLabel.lowercase()}::${title.lowercase()}", replyAction)
        }

        // Personal 1:1 chats never leave the phone — on-device memory + auto-reply only.
        if (sbn.packageName in com.jarvis.agent.agentic.AutoReplyGuard.PERSONAL_MESSAGING_PACKAGES) return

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

    /**
     * On-device contextual auto-reply: guard → learn → compose → send.
     * Location and schedule signals are read locally; personal chats never leave the phone.
     */
    private fun handleAutoReplyFlow(
        sbn: StatusBarNotification,
        extras: Bundle,
        appLabel: String,
        title: String,
        text: String,
        replyAction: Notification.Action?
    ) {
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val sender = title.ifBlank { appLabel }
        val allowed = com.jarvis.agent.agentic.AutoReplyMode.allowed(applicationContext).toSet()
        val blocked = com.jarvis.agent.agentic.AutoReplyMode.blocked(applicationContext).toSet()
        val allowedByGuard = com.jarvis.agent.agentic.AutoReplyGuard.shouldAutoReply(
            sbn.packageName, sender, isGroup, title, text, allowed, blocked
        )
        val active = com.jarvis.agent.agentic.AutoReplyMode.isActive(applicationContext)
        val first = com.jarvis.agent.agentic.AutoReplyBrain.decide(
            sender, text,
            com.jarvis.agent.agentic.AutoReplyMode.customText(applicationContext),
            com.jarvis.agent.agentic.AutoReplyMode.mode(applicationContext)
        )
        if (first.urgent && allowedByGuard && active) {
            AutopilotLog.record(
                applicationContext, "notifications",
                "URGENT: $title ($appLabel) — ${text.take(120)}", false
            )
            com.jarvis.agent.agentic.AgentApprovals.result(
                applicationContext, "URGENT message · $title",
                "${text.take(200)} (${appLabel})"
            )
        }
        if (!active || !allowedByGuard || replyAction == null) {
            if (first.hold && !first.urgent && active) {
                AutopilotLog.record(
                    applicationContext, "notifications",
                    "Auto-reply roka ($title): ${first.reason}", false
                )
            }
            return
        }
        // Claim this sender once before any async location lookup to prevent double replies.
        if (!com.jarvis.agent.agentic.AutoReplyMode.onMessage(
                applicationContext, sbn.packageName, appLabel, title, isGroup, title, text
            )) return
        com.jarvis.agent.agentic.OnDeviceMemory.observeIncoming(applicationContext, sender, text)
        val base = com.jarvis.agent.agentic.AutoReplyBrain.PersonalContext(
            senderAddress = com.jarvis.agent.agentic.OnDeviceMemory.addressFor(applicationContext, sender),
            founderName = com.jarvis.agent.agentic.OnDeviceMemory.founderName(applicationContext),
            customText = com.jarvis.agent.agentic.AutoReplyMode.customText(applicationContext),
            mode = com.jarvis.agent.agentic.AutoReplyMode.mode(applicationContext)
        )

        // "Saif kahan ho?" → live on-device GPS + founder's own saved place name (exact).
        if (first.topic == com.jarvis.agent.agentic.AutoReplyBrain.Topic.LOCATION_ETA &&
            com.jarvis.agent.agentic.AutoReplyBrain.isLocationQuestion(title, text) &&
            !com.jarvis.agent.agentic.AutoReplyBrain.looksLikeInstructionAttack(text) &&
            com.jarvis.agent.agentic.OnDeviceMemory.shareLocationWith(applicationContext, sender, allowed)
        ) {
            scope.launch {
                val loc = com.jarvis.agent.agentic.LocationSkill.current(applicationContext)
                val saved = loc?.let {
                    com.jarvis.agent.agentic.OnDeviceMemory.nearestPlace(applicationContext, it.latitude, it.longitude)
                }
                // System Geocoder can hit a network service → opt-in only, default off.
                val geocoded = if (saved == null && loc != null &&
                    com.jarvis.agent.agentic.OnDeviceMemory.systemGeocodeEnabled(applicationContext)
                ) {
                    com.jarvis.agent.agentic.LocationSkill.describe(applicationContext, loc)
                        .takeIf { !Regex("""^-?\d+\.\d+,\s*-?\d+\.\d+$""").matches(it.trim()) }
                } else null
                val link = if (saved == null && geocoded == null && loc != null) {
                    com.jarvis.agent.agentic.LocationSkill.mapsLink(loc)
                } else null
                deliverAutoReply(
                    sender, text, appLabel, replyAction,
                    base.copy(placeName = saved?.name ?: geocoded, liveLocationLink = link, locationDenied = loc == null),
                    "live-location"
                )
            }
            return
        }

        val load = runCatching { com.jarvis.agent.agentic.FounderDesk.todayLoad(applicationContext) }.getOrDefault(0)
        val personal = base.copy(scheduleTight = load >= 2, scheduleCount = load)
        if (first.topic == com.jarvis.agent.agentic.AutoReplyBrain.Topic.AVAILABILITY_PLAN &&
            com.jarvis.agent.agentic.AutoReplyBrain.isAvailabilityQuestion(title, text)
        ) {
            // "Puchh kar btata hu" is only honest if Marcus actually asks the founder
            // and sends his own answer back with a one-tap Quick Reply.
            askFounderConfirmation(sbn.packageName, sender, appLabel, text, replyAction, load)
        }
        deliverAutoReply(sender, text, appLabel, replyAction, personal, "contextual")
    }

    private fun askFounderConfirmation(
        pkg: String,
        sender: String,
        appLabel: String,
        text: String,
        replyAction: Notification.Action,
        load: Int
    ) {
        val id = "cf_" + System.currentTimeMillis() + "_" + sender.hashCode().toString().replace("-", "")
        com.jarvis.agent.agentic.PendingReplyStore.add(
            applicationContext,
            com.jarvis.agent.agentic.PendingReplyStore.Pending(id, pkg, sender, appLabel, text.take(160))
        )
        companionPendingActions[id] = replyAction
        com.jarvis.agent.agentic.AgentApprovals.ensureChannel(applicationContext)
        val replyIntent = PendingIntent.getBroadcast(
            this, id.hashCode(),
            Intent(this, com.jarvis.agent.agentic.AutoReplyFollowupReceiver::class.java).putExtra("pending_id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val skipIntent = PendingIntent.getBroadcast(
            this, id.hashCode() + 1,
            Intent(this, com.jarvis.agent.agentic.AutoReplyFollowupReceiver::class.java)
                .putExtra("pending_id", id).putExtra("skip", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, com.jarvis.agent.agentic.AgentApprovals.CHANNEL)
            .setSmallIcon(R.drawable.marcus_logo)
            .setContentTitle("Confirm availability · $sender")
            .setContentText("\"${text.take(140)}\" ($appLabel) · aaj schedule load: $load")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "\"${text.take(200)}\" ($appLabel)\nMaine reply kiya ki aap se puchh kar batayega. " +
                    "Apna jawab likho ('Haan aa raha hoon' / 'Aaj nahi') — usi shabdon me wapas bhej dunga."
            ))
            .setAutoCancel(true)
            .addAction(NotificationCompat.Action.Builder(
                R.drawable.marcus_logo,
                "Jawab do",
                replyIntent
            ).addRemoteInput(RemoteInput.Builder("reply_text").setLabel("Aapka jawab").build()).build())
            .addAction(R.drawable.marcus_logo, "Chhodo", skipIntent)
            .build()
        runCatching {
            (getSystemService(NotificationManager::class.java)).notify(Math.abs(id.hashCode()), n)
        }.onFailure {
            com.jarvis.agent.agentic.AgentApprovals.result(
                applicationContext, "Confirm availability · $sender",
                "\"${text.take(160)}\" ($appLabel) — jawab likho: \"Haan / Nahi\" to main wapas bhej dunga."
            )
        }
    }

    private val companionPendingActions: ConcurrentHashMap<String, Notification.Action>
        get() = pendingActions

    private fun deliverAutoReply(
        sender: String,
        text: String,
        appLabel: String,
        replyAction: Notification.Action,
        personal: com.jarvis.agent.agentic.AutoReplyBrain.PersonalContext,
        kind: String
    ) {
        val decision = com.jarvis.agent.agentic.AutoReplyBrain.decide(sender, text, personal)
        val reply = decision.reply ?: return
        val sent = sendRemoteInput(this, replyAction, reply, "$appLabel ($sender) $kind reply")
        AutopilotLog.record(
            applicationContext, "notifications",
            if (sent) "$sender ($appLabel) ko ${decision.topic.name.lowercase()} $kind reply bheja (delivery confirm nahi)"
            else "$sender ($appLabel) ko reply bhejna nahi ho paya",
            false
        )
    }

    override fun onDestroy() {
        scope.cancel()
        if (instance === this) instance = null
        replyActions.clear()
        replyActionsByKey.clear()
        pendingActions.clear()
        super.onDestroy()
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
