package com.jarvis.agent.service.island

/**
 * Deterministic local intent classification for voice/text commands
 * (Project Marcus 2.0, Part 8). Pure Kotlin — no Android types — so the
 * routing rules are unit-testable on the JVM.
 *
 * The router only *classifies*; execution (contact lookup, notification
 * reply, Brain fallback) happens in MarcusCommandProcessor / JarvisOrchestrator,
 * which validate inputs and results before acting.
 */
object IntentRouter {

    enum class Route {
        /** "call Mom" / "phone Mom" — resolve via ContactResolver. */
        CONTACT_CALL,

        /** "reply: I will reach in 20 minutes" / "reply to Mom: …" */
        NOTIFICATION_REPLY,

        /** "read my notifications" — speak recent notification summaries. */
        NOTIFICATION_READ,

        /** "what was that?" — speak the most recent notification. */
        NOTIFICATION_LAST,

        /** Wake phrase with no command after it ("Hey Marcus" alone). */
        WAKE_ONLY,

        /** Everything else: existing local parser / Brain path, unchanged. */
        PASSTHROUGH
    }

    data class Routed(
        val route: Route,
        val contactQuery: String? = null,
        val replyTargetHint: String? = null,
        val replyText: String? = null,
        /** Wake-word-stripped, trimmed command text (original casing kept). */
        val cleanText: String
    )

    private val callRegex = Regex(
        "^(?:please\\s+)?(?:call|phone)(?:\\s+up)?\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val replyWithTargetRegex = Regex(
        "^reply\\s+to\\s+(.+?)\\s*[:,-]\\s*(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val replyRegex = Regex(
        "^reply\\s*[:,-]?\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val readNotificationsRegex = Regex(
        "^(?:please\\s+)?(?:read|check|show)(?:\\s+out\\s+loud)?(?:\\s+my)?\\s+(?:notifications?|messages?|alerts?)(?:\\s+aloud|\\s+out\\s+loud|\\s+for\\s+me)?$",
        RegexOption.IGNORE_CASE
    )

    private val summarizeNotificationsRegex = Regex(
        "^(?:please\\s+)?(?:summarize|summarise|summary\\s+of)(?:\\s+my)?\\s+(?:notifications?|messages?|alerts?)$",
        RegexOption.IGNORE_CASE
    )

    private val lastNotificationRegex = Regex(
        "^(?:(?:what|which)\\s+(?:was\\s+that|notification\\s+was\\s+that|just\\s+happened)|" +
            "read\\s+(?:my\\s+)?(?:last|latest|newest)\\s+notification|what\\s+just\\s+happened)$",
        RegexOption.IGNORE_CASE
    )

    /**
     * Route [wakeStrippedText] (output of MarcusPersonaEngine.stripWakeWord).
     * Matching is case-insensitive; extracted reply text keeps its casing.
     */
    fun route(wakeStrippedText: String): Routed {
        val clean = wakeStrippedText.trim().trimEnd('.', '!', '?')
        if (clean.isEmpty()) {
            return Routed(Route.WAKE_ONLY, cleanText = clean)
        }

        lastNotificationRegex.matchEntire(clean)?.let {
            return Routed(Route.NOTIFICATION_LAST, cleanText = clean)
        }
        if (readNotificationsRegex.matches(clean) || summarizeNotificationsRegex.matches(clean)) {
            return Routed(Route.NOTIFICATION_READ, cleanText = clean)
        }

        replyWithTargetRegex.matchEntire(clean)?.let { match ->
            val hint = match.groupValues[1].trim().trimEnd(':', ',')
            val text = match.groupValues[2].trim()
            if (text.isNotEmpty()) {
                return Routed(
                    route = Route.NOTIFICATION_REPLY,
                    replyTargetHint = hint.takeIf { it.isNotEmpty() },
                    replyText = text,
                    cleanText = clean
                )
            }
        }
        replyRegex.matchEntire(clean)?.let { match ->
            // Guard: "reply" alone or "reply to ..." without a colon was handled
            // above; remaining matches must contain an actual message.
            val text = match.groupValues[1].trim()
            if (text.isNotEmpty() && !text.startsWith("to ", ignoreCase = true)) {
                return Routed(
                    route = Route.NOTIFICATION_REPLY,
                    replyText = text,
                    cleanText = clean
                )
            }
            if (text.startsWith("to ", ignoreCase = true)) {
                val rest = text.substring(3).trim()
                val separator = rest.indexOfAny(charArrayOf(':', ','))
                if (separator > 0) {
                    val hint = rest.substring(0, separator).trim()
                    val body = rest.substring(separator + 1).trim()
                    if (body.isNotEmpty()) {
                        return Routed(
                            route = Route.NOTIFICATION_REPLY,
                            replyTargetHint = hint.takeIf { it.isNotEmpty() },
                            replyText = body,
                            cleanText = clean
                        )
                    }
                }
            }
        }

        callRegex.matchEntire(clean)?.let { match ->
            val query = match.groupValues[1]
                .trim()
                .removeSuffix(" please")
                .trim()
                .trimEnd('.', '!', '?')
            if (query.isNotEmpty() && query.length <= 80) {
                return Routed(
                    route = Route.CONTACT_CALL,
                    contactQuery = query,
                    cleanText = clean
                )
            }
        }

        return Routed(Route.PASSTHROUGH, cleanText = clean)
    }

    /** True when [text] holds a wake phrase anywhere (used for partial results). */
    fun containsWakePhrase(text: String): Boolean =
        Regex("(?i)\\b(?:hey\\s+)?marcus\\b").containsMatchIn(text)

    /** Text after the first wake phrase in [text], trimmed; "" for phrase-only. */
    fun afterWakePhrase(text: String): String {
        val match = Regex("(?i)(?:hey\\s+)?marcus\\b").find(text) ?: return text.trim()
        return text.substring(match.range.last + 1).trim().trimStart(':', ',', '-', ' ')
    }
}
