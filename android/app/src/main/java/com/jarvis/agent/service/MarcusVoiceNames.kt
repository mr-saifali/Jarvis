package com.jarvis.agent.service

/** Pure JVM-safe naam heuristics: Android API 34 se pehle Voice.gender available nahi hota. */
object MarcusVoiceNames {
    private val MALE_NAME_HINTS = listOf(
        "male", "david", "daniel", "george", "fred", "alex", "rishi", "hemant",
        "neel", "prabhat", "arjun", "dev", "google uk english male", "google us english male",
        "en-in-language", "en-us-language"
    )
    private val FEMALE_NAME_HINTS = listOf(
        "female", "samantha", "victoria", "karen", "zira", "susan", "serena", "leela", "kalpana"
    )

    @JvmStatic fun isLikelyMaleVoice(name: String): Boolean {
        val lower = name.lowercase()
        if (FEMALE_NAME_HINTS.any { lower.contains(it) }) return false
        return MALE_NAME_HINTS.any { lower.contains(it) }
    }

    @JvmStatic fun isLikelyFemaleVoice(name: String): Boolean =
        FEMALE_NAME_HINTS.any { name.lowercase().contains(it) }
}
