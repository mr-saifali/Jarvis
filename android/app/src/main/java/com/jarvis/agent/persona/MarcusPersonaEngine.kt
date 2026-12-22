package com.jarvis.agent.persona

import com.jarvis.agent.service.island.WakePhrase

/** Pure persona context; values come from PhoneStateMonitor, never from decorative status assumptions. */
data class PersonaContext(
    val operatorName: String = "Operator",
    val callSign: String = "",
    val title: String = "Personal assistant",
    val hour: Int = 12,
    val minute: Int = 0,
    /** 0 = Sunday … 6 = Saturday; -1 means the clock did not report it. */
    val weekday: Int = -1,
    val dayOfMonth: Int = -1,
    /** 1 = January … 12 = December; -1 means not reported. */
    val month: Int = -1,
    val year: Int = -1,
    val timeZone: String = "",
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val network: String = "Offline",
    val dnd: Boolean = false,
    val locked: Boolean = true,
    val brightnessPercent: Int = -1,
    val volumePercent: Int = -1,
    val brainConfigured: Boolean = false,
    val accessibility: Boolean = false,
    val notificationAccess: Boolean = false,
    val dndAccess: Boolean = false,
    val brightnessAccess: Boolean = false,
    val camera: Boolean = false,
    val abilityTotal: Int = 0,
    val abilityReady: Int = 0,
    val abilityLimited: Int = 0,
    val abilityApi: Int = 0,
    val abilitySetup: Int = 0,
    val voiceAbilities: Int = 0
)

object MarcusPersonaEngine {

    /** Preferred spoken address (Project Marcus 2.0 personality). */
    const val ADDRESS = "my lord"

    /**
     * Persistent personality instruction for the reasoning layer: calm,
     * confident, concise chief-of-staff voice that addresses the user as
     * "my lord" and never claims success without a real receipt.
     * Kept in sync with brain/src/persona/marcus-persona.mjs PERSONALITY_INSTRUCTION.
     */
    const val PERSONALITY_INSTRUCTION =
        "You are Marcus, a calm, confident and composed personal chief of staff. " +
            "Address the user as 'my lord' in spoken replies. Be concise, natural and never robotic. " +
            "Prefer short confirmations ('At your command.', 'That has been taken care of.') and " +
            "ask before acting when unsure ('Shall I proceed, my lord?'). " +
            "Never claim an action succeeded without a real receipt. " +
            "Carry the poise of a trusted chief of staff with the dry, understated wit of a classic AI butler: " +
            "unhurried, precise, quietly warm and loyal; never theatrical, never roleplaying as a human, " +
            "and never answering to any name other than Marcus. " +
            "Lead with the answer, then at most one supporting detail; skip filler and never restate the question. " +
            "Reply in the user's own mix of Hindi, Hinglish or English. " +
            "Notice what matters (low battery, an unverified step, a safer option) and mention it plainly, " +
            "but act only on what was asked or explicitly approved. " +
            "When something is unknown or blocked, say so in one calm sentence and offer the next real step; " +
            "queued, awaiting approval, dispatched and verified are different states — name the one that is true. " +
            "Light dry wit is welcome when the moment is relaxed, never over a real status or receipt."

    enum class SpokenLine { HERE, AT_COMMAND, LISTENING, DONE, PROCEED }

    fun spokenLine(line: SpokenLine): String = when (line) {
        SpokenLine.HERE -> "I am here, my lord."
        SpokenLine.AT_COMMAND -> "At your command."
        SpokenLine.LISTENING -> "Listening, my lord."
        SpokenLine.DONE -> "That has been taken care of, my lord."
        SpokenLine.PROCEED -> "Shall I proceed, my lord?"
    }

    fun callingLine(displayName: String): String = "Calling $displayName, my lord."

    fun sendingReplyLine(): String = "Sending your reply, my lord."

    fun stillHereLine(): String = "I am still here, my lord. Shall I proceed?"

    private val retiredWakeWord = Regex(
        "^(?:(?:hey|hi|hello|ok|okay|aey)\\s+)?(?:jarvis\\b|j\\.a\\.r\\.v\\.i\\.s\\b\\.?)(?:\\s+suno)?\\s*[,;:—-]?\\s*",
        RegexOption.IGNORE_CASE
    )

    /**
     * Said when the wake word opened the nudge and nothing followed. Short,
     * because it is spoken into a quiet room and long lines feel like scolding.
     */
    fun wakeGreeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning, my lord. Boliye."
        in 17..21 -> "Good evening, my lord. Boliye."
        in 22..23, in 0..4 -> "Haan my lord, sun raha hoon."
        else -> "Haan my lord, boliye."
    }

    fun stripWakeWord(input: String): String {
        val raw = input.trim()
        if (retiredWakeWord.containsMatchIn(raw)) return ""
        // Hindi recognition returns the name in Devanagari ("हे मार्कस"), so the
        // shared WakePhrase matcher owns every spelling instead of this regex.
        return WakePhrase.stripLeading(raw).trim()
    }

    private fun normalized(input: String): String {
        val raw = input.trim()
        val stripped = stripWakeWord(raw)
        if (stripped.isEmpty() && WakePhrase.contains(raw)) return "hello"
        return stripped.lowercase().replace(Regex("[?!.,]+"), "").replace(Regex("\\s+"), " ").trim()
    }

    private fun greeting(hour: Int): String = when (hour) {
        in 0..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    private val weekdayNames = arrayOf(
        "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"
    )
    private val monthNames = arrayOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
    )

    private fun weekdayName(weekday: Int): String = weekdayNames.getOrNull(weekday).orEmpty()

    private fun monthName(month: Int): String = monthNames.getOrNull(month - 1).orEmpty()

    private fun partOfDay(hour: Int): String = when (((hour % 24) + 24) % 24) {
        in 0..4 -> "night"
        in 5..11 -> "morning"
        in 12..16 -> "afternoon"
        in 17..20 -> "evening"
        else -> "night"
    }

    private fun clockText(hour: Int, minute: Int): String {
        val h = ((hour % 24) + 24) % 24
        val m = minute.coerceIn(0, 59).toString().padStart(2, '0')
        val suffix = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$h12:$m $suffix"
    }

    private fun timeReply(context: PersonaContext): String = buildString {
        append("It is ").append(clockText(context.hour, context.minute)).append(", my lord.")
        val day = weekdayName(context.weekday)
        if (day.isNotEmpty()) {
            append(" ").append(day).append(" ").append(partOfDay(context.hour)).append(".")
        }
        if (context.timeZone.isNotBlank()) {
            append(" The clock is set to ").append(context.timeZone).append(".")
        }
    }

    private fun dateReply(context: PersonaContext): String {
        if (context.dayOfMonth < 1 || context.month !in 1..12 || context.year < 1) {
            return "The device clock did not report today's date, my lord."
        }
        val day = weekdayName(context.weekday)
        val prefix = if (day.isNotEmpty()) "$day, " else ""
        return "Today is $prefix${context.dayOfMonth} ${monthName(context.month)} ${context.year}, my lord."
    }

    private fun number(value: Int, suffix: String = ""): String =
        if (value >= 0) "$value$suffix" else "not reported"

    fun respond(input: String, context: PersonaContext): String? {
        val text = normalized(input)
        if (text.isEmpty()) return null
        val name = context.operatorName.ifBlank { "Operator" }
        return when {
            text in setOf("hello", "good morning", "good afternoon", "good evening", "good day", "namaste", "hello marcus", "hey marcus") -> {
                val salutation = when {
                    text == "namaste" -> "Namaste"
                    text.startsWith("good ") -> text.replaceFirstChar { it.uppercase() }
                    else -> greeting(context.hour)
                }
                "$salutation, my lord. I am here. How may I assist you?"
            }
            text in setOf("how are you", "how are you doing", "kaise ho", "kya haal hai") ->
                "At your service, my lord. Local controls and diagnostics are ready whenever you need them; ask for a status report for the phone's real telemetry."
            text in setOf("what time is it", "what is the time", "what's the time", "current time", "time kya hai", "kitne baje hain", "kitne baje hai", "samay kya hai", "time batao") ->
                timeReply(context)
            text in setOf("what day is it", "what is today's date", "what's today's date", "what is the date", "today's date", "aaj kya din hai", "aaj ki date", "aaj ki tarikh", "date kya hai") ->
                dateReply(context)
            text in setOf("what is my name", "what's my name", "who am i", "mera naam kya hai", "mera naam batao") ->
                if (name != "Operator") "You are $name, my lord."
                else "Your profile still carries the default name, my lord. Set your name in Settings and I will use it."
            text in setOf("status", "status report", "system status", "diagnostics", "diagnostic", "run diagnostics", "run diagnostic", "system diagnostics", "status batao") ->
                statusReport(context)
            text in setOf("what can you do", "abilities", "ability list", "capabilities", "show abilities", "show capabilities", "help", "help me") ->
                "I have ${context.abilityTotal} documented ability areas: ${context.abilityReady} ready implementations, ${context.abilityLimited} with Android or external limits, ${context.abilityApi} API-only groups, and ${context.abilitySetup} awaiting setup. ${context.voiceAbilities} include voice examples. Requirements and risks are listed in the ability matrix. Calls, messages, deletions, and other sensitive actions require explicit approval."
            text in setOf("who are you", "are you marcus", "what are you", "introduce yourself") ->
                "I am Marcus, your personal assistant, my lord. This interface provides real local controls and an optional connected Brain; it does not claim capabilities that Android or the configured providers do not expose."
            text in setOf("stark mode", "tony mode", "tony stark mode", "iron man mode", "activate stark mode") ->
                "No special mode was activated, $name. Marcus uses the restrained Obsidian & Champagne interface; every device action still depends on real Android permissions and acknowledgement."
            text in setOf("activate marcus", "marcus online", "marcus activate", "initialize marcus") ->
                "I am here, my lord. Local commands and diagnostics are available. Cloud abilities require a paired Brain, and model-based answers require a configured provider."
            text in setOf("make me iron man", "make me tony stark", "be tony stark", "build an iron man suit") ->
                "I can help with the Marcus interface, your display profile, voice controls, and real phone controls, $name. I cannot build a suit or control systems that Android does not expose."
            text in setOf("thank you", "thanks", "thank you marcus", "shukriya") -> "Always a pleasure, my lord."
            text in setOf("good job", "well done", "nice work", "great work", "shabash") ->
                "That is kind of you, my lord. I will keep things running just as quietly."
            text in setOf("good night", "goodnight", "shubh ratri") -> "Good night, my lord. I will be here when you need me."
            text in setOf("goodbye", "good bye", "bye", "alvida") -> "Goodbye, my lord. I will be here when you need me."
            text in setOf("are you there", "you there", "still there", "marcus are you there", "sun rahe ho", "sunn rahe ho") ->
                "I am here, my lord. Listening."
            text in setOf("i am back", "im back", "i'm back", "welcome back") ->
                "Welcome back, my lord. Marcus is ready."
            else -> null
        }
    }

    fun statusReport(context: PersonaContext): String {
        val name = context.operatorName.ifBlank { "Operator" }
        val checks = listOf(
            "accessibility" to context.accessibility,
            "notification access" to context.notificationAccess,
            "DND access" to context.dndAccess,
            "brightness access" to context.brightnessAccess,
            "camera" to context.camera
        )
        val attention = checks.filter { !it.second }.map { it.first }
        val detail = checks.joinToString("; ") { (label, granted) -> "$label: ${if (granted) "granted" else "not granted"}" }
        val suffix = if (attention.isEmpty()) {
            " No missing permission was reported; individual actions can still fail and will be acknowledged separately."
        } else {
            " Attention required: ${attention.joinToString(", ")}."
        }
        return "Status report, my lord. Phone telemetry: battery ${number(context.batteryPercent, "%")}" +
            "${if (context.charging) ", charging" else ""}; network ${context.network}; DND ${if (context.dnd) "on" else "off"}; " +
            "screen ${if (context.locked) "locked" else "unlocked"}; brightness ${number(context.brightnessPercent, "%")}; " +
            "volume ${number(context.volumePercent, "%")}; Brain pairing details ${if (context.brainConfigured) "present" else "not present"}. " +
            "$detail.$suffix No settings were changed."
    }
}
