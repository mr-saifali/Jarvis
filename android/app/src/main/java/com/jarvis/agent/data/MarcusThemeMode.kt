package com.jarvis.agent.data

/** User-visible appearance preference. System follows Android's current night mode. */
enum class MarcusThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    companion object {
        fun fromValue(value: String?): MarcusThemeMode =
            values().firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SYSTEM
    }
}
