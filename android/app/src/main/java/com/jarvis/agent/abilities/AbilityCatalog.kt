package com.jarvis.agent.abilities

import android.content.Context
import com.jarvis.agent.service.StarkPhoneState
import org.json.JSONArray

data class Ability(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val details: String,
    val examples: List<String>,
    val status: String,
    val execution: String,
    val voice: Boolean,
    val sensitive: Boolean,
    val requirements: List<String>,
    val requirementKeys: List<String>
)

data class AbilityCounts(
    val total: Int,
    val ready: Int,
    val limited: Int,
    val api: Int,
    val setup: Int,
    val voice: Int
)

/** Reads the same abilities.json served by the Brain; no network is needed for the guide. */
class AbilityCatalog(context: Context) {
    private val appContext = context.applicationContext

    val abilities: List<Ability> by lazy { load() }
    val categories: List<String> by lazy { abilities.map { it.category }.distinct().sorted() }
    val counts: AbilityCounts by lazy {
        AbilityCounts(
            total = abilities.size,
            ready = abilities.count { it.status == "ready" },
            limited = abilities.count { it.status == "limited" },
            api = abilities.count { it.status == "api" },
            setup = abilities.count { it.status == "setup" },
            voice = abilities.count { it.voice }
        )
    }

    fun filter(query: String, category: String?): List<Ability> {
        val needle = query.trim().lowercase()
        return abilities.filter { ability ->
            (category == null || ability.category == category) && (needle.isEmpty() || listOf(
                ability.id, ability.name, ability.category, ability.description, ability.details,
                ability.examples.joinToString(" "), ability.requirements.joinToString(" ")
            ).joinToString(" ").lowercase().contains(needle))
        }
    }

    /** Only checks state exposed by this phone; target-app and provider claims remain explicitly unverified. */
    fun attentionRequired(ability: Ability, state: StarkPhoneState, brainConfigured: Boolean): List<String> {
        if (ability.status == "setup") return listOf("Setup or connector implementation is still required")
        val missing = ability.requirementKeys.mapNotNull { key ->
            when (key) {
                "brain" -> if (!brainConfigured) "Pair the Brain for this ability" else null
                "network" -> if (state.network == "Offline") "Network connection appears offline" else null
                "accessibility" -> if (!state.accessibility) "Enable the accessibility service" else null
                "notification_access" -> if (!state.notificationAccess) "Grant notification-listener access" else null
                "notifications" -> if (!state.notifications) "Allow posted notifications" else null
                "dnd_access" -> if (!state.dndAccess) "Grant Do Not Disturb access" else null
                "write_settings" -> if (!state.brightnessAccess) "Grant modify-system-settings access" else null
                "camera" -> if (!state.camera) "Grant camera permission" else null
                "microphone" -> if (!state.microphone) "Grant microphone permission" else null
                "sms" -> if (!state.sms) "Grant SMS permission" else null
                "phone" -> if (!state.phone) "Grant phone permission" else null
                "overlay" -> if (!state.overlay) "Grant display-over-apps permission" else null
                "battery_unrestricted" -> if (!state.batteryUnrestricted) "Allow unrestricted battery usage" else null
                "tts" -> if (!state.tts) "Install or enable a text-to-speech engine" else null
                "clock_app" -> if (!state.clockApp) "No compatible clock handler was reported" else null
                "maps_app" -> if (!state.mapsApp) "No compatible maps handler was reported" else null
                "android_28" -> if (state.sdkInt < 28) "Android 9+ is required" else null
                "android_29" -> if (state.sdkInt < 29) "Android 10+ is required" else null
                "llm" -> "Model provider configuration is not verified by this on-device snapshot"
                "vision_model" -> "A vision provider and Android capture hook are required"
                "oauth" -> "OAuth connector setup is not implemented"
                else -> null // approval, installed_app and provider-specific checks happen at execution
            }
        }.distinct().toMutableList()
        if (ability.id == "flashlight" && !state.flashlightHardware) missing.add("No flashlight hardware was reported")
        return missing
    }

    private fun load(): List<Ability> {
        val text = appContext.assets.open("abilities.json").bufferedReader().use { it.readText() }
        val array = JSONArray(text)
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            Ability(
                id = item.getString("id"),
                name = item.getString("name"),
                category = item.getString("category"),
                description = item.getString("description"),
                details = item.getString("details"),
                examples = item.stringList("examples"),
                status = item.getString("status"),
                execution = item.getString("execution"),
                voice = item.optBoolean("voice", false),
                sensitive = item.optBoolean("sensitive", false),
                requirements = item.stringList("requirements"),
                requirementKeys = item.stringList("requirementKeys")
            )
        }
    }

    private fun org.json.JSONObject.stringList(key: String): List<String> {
        val array = optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index -> array.optString(index, "").takeIf { it.isNotBlank() } }
    }
}
