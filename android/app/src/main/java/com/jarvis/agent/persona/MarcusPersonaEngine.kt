package com.jarvis.agent.persona

/** Pure persona context; values come from PhoneStateMonitor, never from decorative HUD assumptions. */
data class PersonaContext(
    val operatorName: String = "Sir",
    val callSign: String = "ALPHA",
    val title: String = "PERSONAL OPERATOR",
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
        val name = context.operatorName.ifBlank { "Sir" }
        return when {
            text in setOf("hello", "good morning", "good afternoon", "good evening", "good day", "namaste", "hello marcus", "hey marcus") -> {
                val salutation = when {
                    text == "namaste" -> "Namaste"
                    text.startsWith("good ") -> text.replaceFirstChar { it.uppercase() }
                    else -> greeting(context.hour)
                }
                "$salutation, $name. MARCUS core is ready. Your call sign is ${context.callSign}; how may I assist you?"
            }
            text in setOf("how are you", "how are you doing", "kaise ho", "kya haal hai") ->
                "I am operating within the permissions you have granted, $name. My local core is ready; ask for a status report for actual phone telemetry."
            text in setOf("status", "status report", "system status", "diagnostics", "diagnostic", "run diagnostics", "run diagnostic", "system diagnostics", "status batao") ->
                statusReport(context)
            text in setOf("what can you do", "abilities", "ability list", "capabilities", "show abilities", "show capabilities", "help", "help me") ->
                "I have ${context.abilityTotal} documented ability areas: ${context.abilityReady} ready implementations, ${context.abilityLimited} with Android or external limits, ${context.abilityApi} API-only groups, and ${context.abilitySetup} awaiting setup. ${context.voiceAbilities} include voice examples. Requirements and risks are listed in the ability matrix. Calls, messages, deletions, and other sensitive actions require explicit approval."
            text in setOf("who are you", "are you marcus", "what are you", "introduce yourself") ->
                "I am MARCUS, your phone-based personal assistant, $name. This is a Stark-inspired software interface with real local controls and an optional connected Brain—not the fictional Marvel system or a claim of Stark Industries affiliation."
            text in setOf("stark mode", "tony mode", "tony stark mode", "iron man mode", "activate stark mode") ->
                "Stark-style HUD active, $name. Operator profile: ${context.callSign} // ${context.title}. The interface is cinematic; every device action still depends on real Android permissions and acknowledgement."
            text in setOf("activate marcus", "marcus online", "marcus activate", "initialize marcus") ->
                "MARCUS core active, $name. Local commands and diagnostics are available. Cloud abilities require a paired Brain, and model-based answers require a configured provider."
            text in setOf("make me iron man", "make me tony stark", "be tony stark", "build an iron man suit") ->
                "I can provide the Stark-style HUD, operator profile, voice protocols, and real phone controls, $name. I cannot build an Iron Man suit or control systems that Android does not expose."
            text in setOf("thank you", "thanks", "thank you marcus", "shukriya") -> "Always a pleasure, $name."
            text in setOf("good night", "goodnight", "shubh ratri") -> "Good night, $name. I will be here when you need me."
            else -> null
        }
    }

    fun statusReport(context: PersonaContext): String {
        val name = context.operatorName.ifBlank { "Sir" }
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
        return "Status report, $name. Phone telemetry: battery ${number(context.batteryPercent, "%")}" +
            "${if (context.charging) ", charging" else ""}; network ${context.network}; DND ${if (context.dnd) "on" else "off"}; " +
            "screen ${if (context.locked) "locked" else "unlocked"}; brightness ${number(context.brightnessPercent, "%")}; " +
            "volume ${number(context.volumePercent, "%")}; Brain link ${if (context.brainConfigured) "configured" else "not paired"}. " +
            "$detail.$suffix No settings were changed."
    }
}
