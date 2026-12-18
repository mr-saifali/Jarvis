package com.jarvis.agent.data

import android.content.Context
import org.json.JSONObject

/** Display-only operator identity. It is never treated as an authentication credential. */
data class OperatorProfile(
    val name: String = "Sir",
    val callSign: String = "ALPHA",
    val title: String = "PERSONAL OPERATOR",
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
                name = clean(value.name, 40).ifBlank { "Sir" },
                callSign = clean(value.callSign, 24).ifBlank { "ALPHA" }.uppercase(),
                title = clean(value.title, 60).ifBlank { "PERSONAL OPERATOR" },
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
                name = prefs.getString("name", "Sir") ?: "Sir",
                callSign = prefs.getString("call_sign", "ALPHA") ?: "ALPHA",
                title = prefs.getString("title", "PERSONAL OPERATOR") ?: "PERSONAL OPERATOR",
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
