package com.jarvis.agent.persona

/** Pure persona context; values come from PhoneStateMonitor, never from decorative status assumptions. */
data class PersonaContext(
    val operatorName: String = "Operator",
    val callSign: String = "",
    val title: String = "Personal assistant",
    val hour: Int = 12,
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
     */
    const val PERSONALITY_INSTRUCTION =
        "You are Marcus, a calm, confident and composed personal chief of staff. " +
            "Address the user as 'my lord' in spoken replies. Be concise, natural and never robotic. " +
            "Prefer short confirmations ('At your command.', 'That has been taken care of.') and " +
            "ask before acting when unsure ('Shall I proceed, my lord?'). " +
            "Never claim an action succeeded without a real receipt."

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

    private val wakeWord = Regex(
        "^(?:(?:hey|hi|hello|ok|okay|aey)\\s+)?marcus\\b(?:\\s+suno)?\\s*[,;:—-]?\\s*",
        RegexOption.IGNORE_CASE
    )
    private val retiredWakeWord = Regex(
        "^(?:(?:hey|hi|hello|ok|okay|aey)\\s+)?(?:jarvis\\b|j\\.a\\.r\\.v\\.i\\.s\\b\\.?)(?:\\s+suno)?\\s*[,;:—-]?\\s*",
        RegexOption.IGNORE_CASE
    )

    fun stripWakeWord(input: String): String {
        val raw = input.trim()
        if (retiredWakeWord.containsMatchIn(raw)) return ""
        return raw.replace(wakeWord, "").trim()
    }

    private fun normalized(input: String): String {
        val raw = input.trim()
        val stripped = stripWakeWord(raw)
        if (stripped.isEmpty() && raw.contains("marcus", ignoreCase = true)) return "hello"
        return stripped.lowercase().replace(Regex("[?!.,]+"), "").replace(Regex("\\s+"), " ").trim()
    }

    private fun greeting(hour: Int): String = when (hour) {
        in 0..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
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
                "At your service, my lord. Local controls and diagnostics are available; ask for a status report for actual phone telemetry."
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
            text in setOf("good night", "goodnight", "shubh ratri") -> "Good night, my lord. I will be here when you need me."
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
