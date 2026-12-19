package com.jarvis.agent.data

import android.content.Context
import org.json.JSONObject

/** Display-only operator identity. It is never treated as an authentication credential. */
data class OperatorProfile(
    val name: String = "Operator",
    val callSign: String = "",
    val title: String = "Personal assistant",
    val language: String = "en-IN"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("callSign", callSign)
        put("title", title)
        put("language", language)
    }

    companion object {
        private val languages = setOf("en-IN", "en-GB", "en-US", "hi-IN")

        fun sanitized(value: OperatorProfile): OperatorProfile {
            fun clean(raw: String, max: Int): String = raw
                .replace(Regex("[\\u0000-\\u001f\\u007f]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(max)
            return OperatorProfile(
                name = clean(value.name, 40).ifBlank { "Operator" },
                callSign = clean(value.callSign, 24).uppercase(),
                title = clean(value.title, 60).ifBlank { "Personal assistant" },
                language = if (value.language in languages) value.language else "en-IN"
            )
        }
    }
}

class OperatorProfileStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("jarvis_operator_profile", Context.MODE_PRIVATE)

    var profile: OperatorProfile
        get() = OperatorProfile.sanitized(
            OperatorProfile(
                name = prefs.getString("name", "Operator") ?: "Operator",
                callSign = prefs.getString("call_sign", "") ?: "",
                title = prefs.getString("title", "Personal assistant") ?: "Personal assistant",
                language = prefs.getString("language", "en-IN") ?: "en-IN"
            )
        )
        set(value) {
            val clean = OperatorProfile.sanitized(value)
            prefs.edit()
                .putString("name", clean.name)
                .putString("call_sign", clean.callSign)
                .putString("title", clean.title)
                .putString("language", clean.language)
                .apply()
        }
}
