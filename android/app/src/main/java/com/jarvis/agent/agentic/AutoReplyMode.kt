package com.jarvis.agent.agentic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Auto-reply flow ("busy mode", "driving mode", "sleep mode").
 * While on, Marcus answers **personal 1:1 chats only**, once per person,
 * through the chat's own notification reply button. Ads, sponsors, brand
 * broadcasts, OTP/bank/transaction/delivery messages and groups are skipped
 * by [AutoReplyGuard]. Allow/block lists give the operator final control.
 */
object AutoReplyMode {
    private const val PREFS = "marcus_autoreply"
    val MESSAGING_PACKAGES = AutoReplyGuard.PERSONAL_MESSAGING_PACKAGES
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
            "driving" -> "Main abhi drive kar raha hoon 🚗 thodi der me reply karta hoon. — Marcus"
            "sleep" -> "Abhi so raha hoon 😴 subah reply karunga. — Marcus"
            "meeting" -> "Meeting me hoon, free hote hi reply karta hoon. — Marcus"
            "gym" -> "Gym me hoon 💪 baad me baat karte hain. — Marcus"
            else -> "Abhi busy hoon, thodi der me reply karta hoon. — Marcus"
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

    private fun listPref(c: Context, key: String): List<String> = runCatching {
        val arr = JSONArray(prefs(c).getString(key, "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    private fun addListPref(c: Context, key: String, value: String) {
        val clean = value.trim().take(60)
        if (clean.isBlank()) return
        val arr = JSONArray()
        listPref(c, key).filter { !it.equals(clean, ignoreCase = true) }.forEach { arr.put(it) }
        arr.put(clean)
        prefs(c).edit().putString(key, arr.toString()).apply()
    }

    private fun removeListPref(c: Context, key: String, value: String) {
        val arr = JSONArray()
        listPref(c, key).filter { !it.equals(value.trim(), ignoreCase = true) }.forEach { arr.put(it) }
        prefs(c).edit().putString(key, arr.toString()).apply()
    }

    fun allowed(c: Context): List<String> = listPref(c, "allow_list")
    fun blocked(c: Context): List<String> = listPref(c, "block_list")
    fun allow(c: Context, name: String) = addListPref(c, "allow_list", name)
    fun block(c: Context, name: String) = addListPref(c, "block_list", name)
    fun unblock(c: Context, name: String) = removeListPref(c, "block_list", name)

    fun rulesText(c: Context): String =
        "Sir, auto-reply flow: ${if (isActive(c)) "chalu" else "band"} · har message ka matlab padh kar alag, human Hinglish reply; sirf asli 1:1 personal chats, ads/sponsors/groups/OTP/transaction/payment kabhi nahi. " +
            "Allow: ${allowed(c).joinToString(", ").ifBlank { "koi nahi" }} · Block: ${blocked(c).joinToString(", ").ifBlank { "koi nahi" }}."

    @JvmOverloads
    @Synchronized
    fun onMessage(
        c: Context,
        pkg: String,
        app: String,
        sender: String,
        isGroup: Boolean,
        title: String = "",
        text: String = ""
    ): Boolean {
        if (sender.isBlank() || !isActive(c)) return false
        if (!AutoReplyGuard.shouldAutoReply(pkg, sender, isGroup, title, text, allowed(c).toSet(), blocked(c).toSet())) {
            if (com.jarvis.agent.service.AutopilotLog.moduleEnabled(c, "notifications")) {
                com.jarvis.agent.service.AutopilotLog.record(
                    c,
                    "notifications",
                    "Auto-reply skip: ${sender.take(60)} (${app}) — ad/sponsor/group ya automated message",
                    false
                )
            }
            return false
        }
        val arr = runCatching { JSONArray(prefs(c).getString("missed", "[]")) }.getOrDefault(JSONArray())
        var found = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("who") == sender && o.optString("app") == app) { o.put("n", o.optInt("n") + 1); found = true }
        }
        if (!found && arr.length() < 60) arr.put(JSONObject().put("who", sender).put("app", app).put("n", 1))
        prefs(c).edit().putString("missed", arr.toString()).apply()
        val key = "$pkg::${sender.lowercase()}"
        return repliedThisSession.add(key)
    }
}
