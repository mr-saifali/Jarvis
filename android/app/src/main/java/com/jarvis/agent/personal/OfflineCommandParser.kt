package com.jarvis.agent.personal

/** A validated local action. Sensitive communication and arbitrary UI actions are intentionally excluded. */
data class LocalAction(
    val type: String,
    val label: String,
    val parameters: Map<String, Any?> = emptyMap(),
    val requiresUnlock: Boolean = false,
    val stopOnFailure: Boolean = false
)

/**
 * Deterministic parser for a small set of explicit, safe on-phone commands.
 * Returns null for negation, uncertainty, sensitive work, arbitrary UI and anything unfamiliar.
 */
object OfflineCommandParser {
    private const val POLITE_SUFFIX = "(?:\\s+(?:please|karo|kar\\s+do|kholo))?"
    private const val SWITCH_WORDS = "(on|off|chalu|band|enable|disable|activate|deactivate)"

    fun parse(input: String): List<LocalAction>? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.length > 1000) return null
        val parts = raw.split(Regex("\\s*(?:;|\\bthen\\b|\\bphir\\b|\\bfir\\b|\\baur\\b|\\band\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
        if (parts.isEmpty() || parts.size > 6 || parts.any { it.isEmpty() || it.length > 500 }) return null
        val parsed = parts.map { parseSingle(it) }
        if (parsed.any { it == null }) return null
        return parsed.filterNotNull().mapIndexed { index, action ->
            action.copy(stopOnFailure = parts.size > 1 && index > 0)
        }
    }

    private fun action(
        type: String,
        label: String,
        parameters: Map<String, Any?> = emptyMap(),
        requiresUnlock: Boolean = false
    ) = LocalAction(type, label, parameters, requiresUnlock)

    private fun parseSingle(raw: String): LocalAction? {
        val original = raw.trim().trimEnd('.', '!', '?', ',')
        val lower = original.lowercase().replace(Regex("\\s+"), " ").trim()
        if (lower.isEmpty()) return null

        // "Do Not Disturb" is a product name, not a negation. Every other explicit
        // negation or hedge is sent to the approval-gated Brain path unchanged.
        val negationScan = lower.replace(Regex("\\bdo\\s+not\\s+disturb\\b"), "dnd")
        if (Regex("\\b(?:don['’]t|do\\s+not|dont|never|mat|nahi|nahin|maybe|perhaps|probably|roughly|around|approximately)\\b")
            .containsMatchIn(negationScan)
        ) return null

        // URLs and system panels must be recognized before the generic app launcher.
        Regex("^(?:open\\s+)?(https?://\\S+)$", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            return action("open_url", "Open ${it.groupValues[1]}", mapOf("url" to it.groupValues[1]), true)
        }
        Regex("^(?:open\\s+)?(wi-?fi|bluetooth|sound|battery)(?:\\s+ki)?\\s+settings?$POLITE_SUFFIX", RegexOption.IGNORE_CASE)
            .matchEntire(lower)?.let {
                val panel = it.groupValues[1].replace("-", "")
                return action("open_settings", "Open $panel settings", mapOf("panel" to panel), true)
            }

        parseSwitch(lower, "(?:flashlight|torch)", "set_flashlight", "Turn on flashlight", "Turn off flashlight")?.let { return it }
        parseSwitch(lower, "(?:dnd|do\\s+not\\s+disturb)", "set_dnd", "Enable Do Not Disturb", "Disable Do Not Disturb")?.let { return it }
        if (lower.contains("flashlight") || lower.contains("torch") || lower.contains("dnd") || lower.contains("do not disturb")) return null

        Regex("^(?:(?:set|change|adjust)\\s+)?(?:the\\s+)?(?:screen\\s+)?brightness\\s*(?:to\\s*)?(\\d{1,3})\\s*(?:%|percent)?$POLITE_SUFFIX")
            .matchEntire(lower)?.let {
                val level = it.groupValues[1].toInt()
                if (level !in 5..100) return null
                return action("set_brightness", "Set brightness to $level%", mapOf("level" to level))
            }
        Regex("^(?:(?:set|change|adjust)\\s+)?(?:the\\s+)?(?:media\\s+)?volume\\s*(?:to\\s*)?(\\d{1,3})\\s*(?:%|percent)?$POLITE_SUFFIX")
            .matchEntire(lower)?.let {
                val level = it.groupValues[1].toInt()
                if (level !in 0..100) return null
                return action("set_volume", "Set volume to $level%", mapOf("level" to level, "mode" to "level"))
            }
        if (lower.contains("brightness") || lower.contains("volume")) return null

        Regex("^(?:please\\s+)?(?:turn\\s+)?(mute|unmute)(?:\\s+(?:the\\s+)?(?:phone|ringer|media))?$POLITE_SUFFIX")
            .matchEntire(lower)?.let {
                val mute = it.groupValues[1] == "mute"
                return action("set_volume", if (mute) "Mute phone" else "Unmute phone", mapOf("mode" to if (mute) "mute" else "unmute"))
            }
        Regex("^(?:set\\s+)?(?:the\\s+)?vibrate\\s+mode$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("set_volume", "Set phone to vibrate", mapOf("mode" to "vibrate"))
        }
        Regex("^(?:set\\s+)?(?:the\\s+)?phone\\s+to\\s+vibrate$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("set_volume", "Set phone to vibrate", mapOf("mode" to "vibrate"))
        }
        Regex("^(?:set\\s+)?(?:the\\s+)?ringer\\s+to\\s+normal$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("set_volume", "Unmute phone", mapOf("mode" to "unmute"))
        }

        parseAlarm(lower)?.let { return it }
        parseTimer(lower)?.let { return it }
        if (lower.contains("alarm") || lower.contains("timer")) return null

        Regex("^play\\s+(.+?)\\s+on\\s+youtube$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val query = it.groupValues[1].trim().take(200)
            if (query.isEmpty()) return null
            return action("play_youtube", "Search YouTube: $query", mapOf("query" to query), true)
        }
        Regex("^youtube\\s+search\\s+(.+)$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val query = it.groupValues[1].trim().take(200)
            if (query.isEmpty()) return null
            return action("play_youtube", "Search YouTube: $query", mapOf("query" to query), true)
        }

        Regex("^(?:please\\s+)?(?:next|skip)\\s+(?:song|track|music)$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("media_control", "Next track", mapOf("command" to "next"))
        }
        Regex("^(?:please\\s+)?(?:previous|prev)\\s+(?:song|track|music)$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("media_control", "Previous track", mapOf("command" to "previous"))
        }
        Regex("^(?:please\\s+)?pause\\s+(?:music|media|song|playback)$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("media_control", "Pause media", mapOf("command" to "pause"))
        }
        Regex("^(?:please\\s+)?play\\s+(?:music|media|song)$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("media_control", "Play media", mapOf("command" to "play"))
        }

        Regex("^(?:navigate|directions)(?:\\s+to)?\\s+(.+)$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val destination = it.groupValues[1].trim().take(200)
            if (destination.isEmpty()) return null
            return action("navigate_maps", "Navigate to $destination", mapOf("destination" to destination), true)
        }
        Regex("^copy\\s+(.+?)\\s+to\\s+clipboard$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val text = it.groupValues[1].trim().take(1000)
            if (text.isEmpty()) return null
            return action("copy_clipboard", "Copy text to clipboard", mapOf("text" to text))
        }
        Regex("^(?:say|speak(?:\\s+aloud)?)\\s+(.+)$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val text = it.groupValues[1].trim().take(500)
            if (text.isEmpty()) return null
            return action("speak_tts", "Speak aloud", mapOf("text" to text))
        }
        Regex("^notify\\s+me\\s*(?:that\\s+|with\\s+|:)?(.+)$POLITE_SUFFIX", RegexOption.IGNORE_CASE).matchEntire(original)?.let {
            val message = it.groupValues[1].trim().take(300)
            if (message.isEmpty()) return null
            return action("notify", "Show JARVIS notification", mapOf("title" to "J.A.R.V.I.S.", "message" to message))
        }

        Regex("^(?:ring|find)(?:\\s+my)?\\s+phone$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("ring_phone", "Ring phone", mapOf("message" to "JARVIS is locating your phone"))
        }
        Regex("^open\\s+quick\\s+settings$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("open_quick_settings", "Open Quick Settings", requiresUnlock = true)
        }
        Regex("^open\\s+notifications?$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("open_notifications", "Open notifications", requiresUnlock = true)
        }
        Regex("^go\\s+home$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("navigate_home", "Go home", requiresUnlock = true)
        }
        Regex("^go\\s+back$POLITE_SUFFIX").matchEntire(lower)?.let {
            return action("navigate_back", "Go back", requiresUnlock = true)
        }

        Regex("^(?:open|launch|start)\\s+([a-z0-9_+.-]+(?:\\s+[a-z0-9_+.-]+)?)\\s*(?:kholo)?$", RegexOption.IGNORE_CASE)
            .matchEntire(original)?.let {
                val app = it.groupValues[1].trim().take(80)
                if (app.isEmpty() || app.equals("quick settings", true) || app.startsWith("notification", true)) return null
                return action("open_app", "Open $app", mapOf("app" to app), true)
            }
        Regex("^([a-z0-9_+.-]+(?:\\s+[a-z0-9_+.-]+)?)\\s+kholo$", RegexOption.IGNORE_CASE)
            .matchEntire(original)?.let {
                val app = it.groupValues[1].trim().take(80)
                if (app.isEmpty()) return null
                return action("open_app", "Open $app", mapOf("app" to app), true)
            }

        // Calls, SMS, messaging, screenshots, deletions, lock-screen commands, arbitrary
        // taps/scrolling, battery-saver toggles and unknown requests always return null.
        return null
    }

    private fun parseSwitch(lower: String, subject: String, type: String, onLabel: String, offLabel: String): LocalAction? {
        val actionFirst = Regex("^(?:please\\s+)?(?:turn\\s+)?$SWITCH_WORDS\\s+(?:the\\s+)?$subject$POLITE_SUFFIX")
            .matchEntire(lower)
        val subjectFirst = Regex("^(?:the\\s+)?$subject\\s+$SWITCH_WORDS$POLITE_SUFFIX")
            .matchEntire(lower)
        val word = actionFirst?.groupValues?.get(1) ?: subjectFirst?.groupValues?.get(1) ?: return null
        val enabled = word in setOf("on", "chalu", "enable", "activate")
        return action(type, if (enabled) onLabel else offLabel, mapOf("enabled" to enabled))
    }

    private fun parseTimer(lower: String): LocalAction? {
        val units = "(seconds?|secs?|minutes?|mins?|hours?|hrs?)"
        val match = Regex("^(?:(?:set|start|create)\\s+)?(?:a\\s+)?timer\\s*(?:for\\s*)?(\\d+)\\s*$units$POLITE_SUFFIX")
            .matchEntire(lower)
            ?: Regex("^(?:set\\s+)?(\\d+)\\s*$units\\s+timer$POLITE_SUFFIX").matchEntire(lower)
            ?: return null
        val quantity = match.groupValues[1].toLongOrNull() ?: return null
        val unit = match.groupValues[2]
        val seconds = when {
            unit.startsWith("h") -> quantity * 3600
            unit.startsWith("m") -> quantity * 60
            else -> quantity
        }
        if (seconds !in 1..86400) return null
        return action("set_timer", "Set timer for ${seconds}s", mapOf(
            "seconds" to seconds.toInt(),
            "timerLabel" to "JARVIS Timer"
        ), true)
    }

    private fun parseAlarm(lower: String): LocalAction? {
        val match = Regex("^(?:(?:set|create|make)\\s+)?(?:an?\\s+)?alarm\\s*(?:for|at)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?(?:\\s+(?:please|karo|kar\\s+do|lagao))?")
            .matchEntire(lower)
            ?: Regex("^(subah|shaam|raat)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s*ka\\s*alarm(?:\\s+(?:please|karo|kar\\s+do|lagao))?")
            .matchEntire(lower)
            ?: return null
        val groups = match.groupValues
        val hinglishPrefix = if (groups.size > 4 && groups[1] in listOf("subah", "shaam", "raat")) groups[1] else ""
        val hourIndex = if (hinglishPrefix.isNotEmpty()) 2 else 1
        val minuteIndex = hourIndex + 1
        val suffixIndex = hourIndex + 2
        var hour = groups[hourIndex].toIntOrNull() ?: return null
        val minute = groups[minuteIndex].ifEmpty { "0" }.toIntOrNull() ?: return null
        if (minute !in 0..59) return null
        val suffix = groups.getOrElse(suffixIndex) { "" }
        when {
            suffix == "am" -> {
                if (hour !in 1..12) return null
                hour %= 12
            }
            suffix == "pm" -> {
                if (hour !in 1..12) return null
                hour = hour % 12 + 12
            }
            hinglishPrefix == "subah" -> {
                if (hour !in 1..12) return null
                hour %= 12
            }
            hinglishPrefix == "shaam" || hinglishPrefix == "raat" -> {
                if (hour !in 1..12) return null
                hour = hour % 12 + 12
            }
            hour !in 0..23 -> return null
        }
        val time = "%02d:%02d".format(hour, minute)
        return action("set_alarm", "Set alarm for $time", mapOf(
            "time" to time,
            "alarmLabel" to "JARVIS Alarm"
        ), true)
    }
}
