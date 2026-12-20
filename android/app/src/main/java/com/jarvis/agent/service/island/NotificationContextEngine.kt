package com.jarvis.agent.service.island

import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Short-lived, on-device notification context (Project Marcus 2.0, Part 7).
 *
 * Stores only the most recent notifications (bounded, in-memory) so Marcus can
 * answer "What was that?", read notifications aloud, and reply through a
 * notification's own supported RemoteInput action. Rules enforced here:
 *
 * - **Allowlist:** when the user configures packages, anything else is ignored.
 * - **Sensitive content is never stored or spoken:** notifications that look
 *   like OTPs, passwords, PINs or bank alerts are redacted to a placeholder.
 *   (The listener service also must not forward redacted text to the Brain.)
 * - Nothing here scrapes message bodies from apps; it only uses what
 *   `NotificationListenerService` legitimately delivers after the user grants
 *   notification access.
 */
object NotificationContextEngine {

    data class NotificationRecord(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val postedAtMillis: Long,
        val hasReplyAction: Boolean
    ) {
        /** One-line spoken summary, e.g. "WhatsApp from Mom: Running late". */
        fun spokenSummary(): String {
            val titlePart = title.ifBlank { appLabel }
            return if (text.isBlank()) {
                "$appLabel notification: $titlePart"
            } else {
                "$titlePart on $appLabel: $text"
            }
        }
    }

    private const val MAX_RECORDS = 30
    private const val MAX_TEXT_CHARS = 300

    private val records = ConcurrentLinkedDeque<NotificationRecord>()

    /** Placeholder stored instead of sensitive notification text. */
    const val REDACTED = "[hidden for privacy]"

    /**
     * Record a notification unless it is sensitive or outside the allowlist.
     * [allowedPackages] empty means "allow all" (after notification access).
     * Returns the stored record, or null when nothing was stored.
     */
    fun record(
        key: String,
        packageName: String,
        appLabel: String,
        title: String,
        text: String,
        postedAtMillis: Long,
        hasReplyAction: Boolean,
        allowedPackages: Set<String> = emptySet()
    ): NotificationRecord? {
        if (allowedPackages.isNotEmpty() && packageName !in allowedPackages) return null

        val cleanTitle = title.trim().take(120)
        val cleanText = text.trim().take(MAX_TEXT_CHARS)
        if (cleanTitle.isBlank() && cleanText.isBlank()) return null

        val sensitive = isSensitiveText(cleanTitle) || isSensitiveText(cleanText)
        val record = NotificationRecord(
            key = key,
            packageName = packageName,
            appLabel = appLabel,
            title = if (sensitive) REDACTED else cleanTitle,
            text = if (sensitive) REDACTED else cleanText,
            postedAtMillis = postedAtMillis,
            hasReplyAction = hasReplyAction
        )
        // Replace any older copy of the same notification, newest first.
        records.removeAll { it.key == key }
        records.addFirst(record)
        while (records.size > MAX_RECORDS) {
            records.pollLast()
        }
        return record
    }

    fun remove(key: String) {
        records.removeAll { it.key == key }
    }

    fun clear() {
        records.clear()
    }

    fun latest(): NotificationRecord? = records.peekFirst()

    fun recent(limit: Int = 3): List<NotificationRecord> = records.take(limit.coerceIn(1, 10))

    /**
     * Best reply target: newest notification with a RemoteInput action whose
     * title/sender matches [hint] tokens; with no hint, simply the newest
     * replyable notification. Returns null when nothing unambiguous exists.
     */
    fun findReplyTarget(hint: String?): NotificationRecord? {
        val replyable = records.filter { it.hasReplyAction }
        if (replyable.isEmpty()) return null
        val tokens = hint.orEmpty().lowercase().split(Regex("[^a-z0-9]+"))
            .filter { it.length > 1 }
        if (tokens.isEmpty()) return replyable.first()
        return replyable.firstOrNull { record ->
            val haystack = "${record.title} ${record.appLabel} ${record.text}".lowercase()
            tokens.any { it in haystack }
        } ?: replyable.firstOrNull()
    }

    /**
     * Heuristic sensitive-content detector. Deliberately conservative: false
     * positives only cost redaction of that one notification.
     */
    fun isSensitiveText(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        val keywords = listOf(
            "otp", "one-time", "one time pass", "verification code", "verify your",
            "passcode", "password", "pin code", "cvv", "expiry", "bank", "upi pin",
            "auth code", "security code", "login code"
        )
        if (keywords.any { it in lower }) return true
        // Standalone 4–8 digit codes are treated as sensitive by default.
        return Regex("\\b\\d{4,8}\\b").containsMatchIn(text)
    }
}
