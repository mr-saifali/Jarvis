package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Auto-reply mode ("driving mode", "busy mode", "sleep mode").
 * While on, Marcus answers personal chats once per person through the
 * chat's own notification reply button, and keeps a list of who wrote so it
 * can tell you when you're back. Only messaging apps, only 1:1 replies once
 * per sender, and it turns itself off when the chosen time runs out.
 */
object AutoReplyMode {
    private const val PREFS = "marcus_autoreply"
    val MESSAGING_PACKAGES = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thunderdog.challegram",
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.instagram.android",
        "com.facebook.orca", "com.Slack", "com.discord", "com.snapchat.android"
    )
    private val repliedThisSession = HashSet<String>()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isActive(c: Context): Boolean {
        val p = prefs(c)
        if (!p.getBoolean("on", false)) return false
        val until = p.getLong("until", 0L)
        if (until in 1 until System.currentTimeMillis()) { stop(c); return false }
        return true
    }

    fun mode(c: Context): String = prefs(c).getString("mode", "busy") ?: "busy"
    fun customText(c: Context): String = prefs(c).getString("custom", "").orEmpty()
    fun setCustomText(c: Context, text: String) = prefs(c).edit().putString("custom", text.trim().take(200)).apply()

    fun message(c: Context): String {
        customText(c).takeIf { it.isNotBlank() }?.let { return it }
        return when (mode(c)) {
            "driving" -> "Main abhi drive kar raha hoon 🚗 thodi der me reply karta hoon. (Marcus, auto-reply)"
            "sleep" -> "Abhi so raha hoon 😴 subah reply karunga. (Marcus, auto-reply)"
            "meeting" -> "Meeting me hoon, free hote hi reply karta hoon. (Marcus, auto-reply)"
            "gym" -> "Gym me hoon 💪 baad me baat karte hain. (Marcus, auto-reply)"
            else -> "Abhi busy hoon, thodi der me reply karta hoon. (Marcus, auto-reply)"
        }
    }

    fun start(c: Context, mode: String, minutes: Int?) {
        repliedThisSession.clear()
        prefs(c).edit()
            .putBoolean("on", true)
            .putString("mode", mode)
            .putLong("until", if (minutes != null && minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L)
            .putString("missed", "[]")
            .apply()
    }

    /** Turns off and returns who wrote while it was on. */
    fun stop(c: Context): List<String> {
        val missed = missed(c)
        prefs(c).edit().putBoolean("on", false).putLong("until", 0L).apply()
        repliedThisSession.clear()
        return missed
    }

    fun missed(c: Context): List<String> = runCatching {
        val arr = JSONArray(prefs(c).getString("missed", "[]"))
        (0 until arr.length()).map { arr.getJSONObject(it).let { o -> "${o.optString("who")} (${o.optString("app")}) ×${o.optInt("n")}" } }
    }.getOrDefault(emptyList())

    /** Called by the notification listener. Returns true when a reply should be sent now. */
    @Synchronized
    fun onMessage(c: Context, pkg: String, app: String, sender: String, isGroup: Boolean): Boolean {
        if (pkg !in MESSAGING_PACKAGES || sender.isBlank() || !isActive(c)) return false
        val arr = runCatching { JSONArray(prefs(c).getString("missed", "[]")) }.getOrDefault(JSONArray())
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("who") == sender && o.optString("app") == app) { o.put("n", o.optInt("n") + 1); found = true }
        }
        if (!found && arr.length() < 60) arr.put(JSONObject().put("who", sender).put("app", app).put("n", 1))
        prefs(c).edit().putString("missed", arr.toString()).apply()
        if (isGroup) return false
        val key = "$pkg::${sender.lowercase()}"
        return repliedThisSession.add(key)
    }
}
