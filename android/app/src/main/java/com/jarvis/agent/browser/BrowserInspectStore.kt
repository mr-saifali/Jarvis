package com.jarvis.agent.browser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local DevTools buffer for Jarvis's in-app browser: console messages, page
 * errors and the user's latest Inspect snapshot. Nothing is uploaded to a
 * third party; Marcus can read the snapshot on-device via browser_inspect.
 */
object BrowserInspectStore {
    private const val PREFS = "jarvis_browser_inspect"
    private const val KEY_CONSOLE = "console"
    private const val KEY_LABEL = "snapshot_label"
    private const val KEY_SNAPSHOT = "snapshot"
    private const val MAX_CONSOLE = 120

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun addConsole(level: String, message: String) {
        val ctx = AppHolder.context ?: return
        val p = prefs(ctx)
        val arr = runCatching { JSONArray(p.getString(KEY_CONSOLE, "[]")) }.getOrDefault(JSONArray())
        arr.put(
            JSONObject()
                .put("level", level.take(20))
                .put("message", message.take(600))
                .put("at", System.currentTimeMillis())
        )
        while (arr.length() > MAX_CONSOLE) arr.remove(0)
        p.edit().putString(KEY_CONSOLE, arr.toString()).apply()
    }

    fun console(c: Context): List<JSONObject> {
        val arr = runCatching { JSONArray(prefs(c).getString(KEY_CONSOLE, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.reversed()
    }

    fun clearConsole(c: Context) = prefs(c).edit().remove(KEY_CONSOLE).apply()

    fun saveSnapshot(c: Context, label: String, text: String) {
        prefs(c).edit()
            .putString(KEY_LABEL, label.take(60))
            .putString(KEY_SNAPSHOT, text.take(24_000))
            .apply()
    }

    fun lastSnapshot(c: Context): Pair<String, String>? {
        val p = prefs(c)
        val text = p.getString(KEY_SNAPSHOT, "").orEmpty()
        if (text.isBlank()) return null
        return (p.getString(KEY_LABEL, "") ?: "Inspect snapshot") to text
    }

    /** Set once from JarvisBrowserScreen so WebChromeClient callbacks can log without a Context field. */
    object AppHolder {
        @Volatile var context: android.content.Context? = null
    }
}
